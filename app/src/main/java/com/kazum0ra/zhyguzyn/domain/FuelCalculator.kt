package com.kazum0ra.zhyguzyn.domain

/**
 * Уся логіка розрахунків пального. Чисті функції без залежностей від Android.
 *
 * Метод «від повного бака до повного бака»: якщо між двома заправками до повного
 * проїхано D км і за цей час (включно з другою повною заправкою) залито L літрів,
 * то витрата = L / D × 100.
 *
 * Те саме працює і з заправкою «з порожнього бака»: перед нею в баку 0 л, тож усе,
 * що було в баку після попередньої відомої точки (повний бак або попередній «порожній»)
 * плюс долито між ними, — спалено. Такі заправки дають точний рівень і точну витрату.
 *
 * Лічильник може обнулятися (наприклад, рахує 0–999,9 км, а потім знову з нуля).
 * Тоді пробіг між двома показниками рахується з урахуванням переходу через нуль,
 * а між сусідніми заправками має бути менше одного повного оберту лічильника.
 */
object FuelCalculator {

    /**
     * Хронологічний порядок заправок. Якщо лічильник не обнуляється — за пробігом,
     * інакше пробіг не монотонний, тож за датою, а в межах дня — за порядком введення.
     */
    fun sortChronologically(refuels: List<Refuel>, odometerRolloverKm: Double): List<Refuel> =
        if (odometerRolloverKm > 0.0) {
            refuels.sortedWith(compareBy<Refuel>({ it.date }, { it.id }))
        } else {
            refuels.sortedWith(compareBy<Refuel>({ it.odometerKm }, { it.date }, { it.id }))
        }

    /** Пройдено км між двома показниками лічильника. */
    fun distanceKm(fromKm: Double, toKm: Double, odometerRolloverKm: Double): Double {
        val diff = toKm - fromKm
        if (odometerRolloverKm <= 0.0) return diff
        val wrapped = diff % odometerRolloverKm
        return if (wrapped < 0.0) wrapped + odometerRolloverKm else wrapped
    }

    fun calculate(refuels: List<Refuel>, settings: TankSettings): FuelStats {
        val capacity = settings.capacityLiters.coerceAtLeast(0.0)
        val rollover = settings.odometerRolloverKm.coerceAtLeast(0.0)
        val sorted = sortChronologically(refuels, rollover)
        val steps = stepDistances(sorted, rollover)
        val intervals = intervals(sorted, steps, capacity)
        val (average, source) = chooseAverage(sorted, steps, intervals, settings)
        return FuelStats(
            capacityLiters = capacity,
            odometerRolloverKm = rollover,
            refuelCount = sorted.size,
            totalDistanceKm = steps.sum(),
            totalLiters = sorted.sumOf { it.liters },
            lastOdometerKm = sorted.lastOrNull()?.odometerKm,
            intervals = intervals,
            lastIntervalConsumption = intervals.lastOrNull()?.litersPer100Km,
            averageConsumption = average,
            consumptionSource = source,
            measuredConsumption = averageConsumption(intervals) ?: allRefuelsConsumption(sorted, steps),
            fuelAfterLastRefuel = fuelAfterLastRefuel(
                sorted,
                steps,
                settings.copy(capacityLiters = capacity),
                average,
            ),
        )
    }

    /** Мінімум заправок для приблизного розрахунку «від заправки до заправки». */
    const val MIN_REFUELS_FOR_ALL_REFUELS = 3

    /**
     * Середня витрата. Якщо в налаштуваннях обрано задану норму ([ConsumptionMode.MANUAL]) —
     * завжди вона. Інакше за пріоритетом:
     * 1) точні інтервали (повний / порожній бак), якщо є хоча б один;
     * 2) приблизно за всіма заправками, якщо їх щонайменше [MIN_REFUELS_FOR_ALL_REFUELS];
     * 3) норма з налаштувань, якщо задана.
     */
    private fun chooseAverage(
        sorted: List<Refuel>,
        steps: List<Double>,
        intervals: List<ConsumptionInterval>,
        settings: TankSettings,
    ): Pair<Double?, ConsumptionSource?> {
        val manualConsumption = settings.manualConsumption
        if (settings.consumptionMode == ConsumptionMode.MANUAL && manualConsumption > 0.0) {
            return manualConsumption to ConsumptionSource.FIXED
        }
        averageConsumption(intervals)?.let { return it to ConsumptionSource.FULL_TO_FULL }
        allRefuelsConsumption(sorted, steps)?.let { return it to ConsumptionSource.ALL_REFUELS }
        if (manualConsumption > 0.0) return manualConsumption to ConsumptionSource.MANUAL
        return null to null
    }

    /**
     * «Від заправки до заправки» за весь період: вважаємо, що кожною заправкою
     * доливали те, що спалили з попередньої. Літри першої заправки не рахуються —
     * їх спалено вже після неї. Похибка не більша за один бак на весь пробіг.
     */
    fun allRefuelsConsumption(sorted: List<Refuel>, steps: List<Double>): Double? {
        if (sorted.size < MIN_REFUELS_FOR_ALL_REFUELS) return null
        val distance = steps.drop(1).sum()
        if (distance <= 0.0) return null
        return sorted.drop(1).sumOf { it.liters } / distance * 100.0
    }

    /** steps[i] — км між заправкою i-1 та i (steps[0] = 0). */
    private fun stepDistances(sorted: List<Refuel>, rollover: Double): List<Double> =
        sorted.indices.map { i ->
            if (i == 0) 0.0
            else distanceKm(sorted[i - 1].odometerKm, sorted[i].odometerKm, rollover).coerceAtLeast(0.0)
        }

    /**
     * Рівень у баку одразу після заправки, якщо його відомо точно:
     * до повного — об'єм бака, з порожнього бака — залиті літри. Інакше null.
     */
    fun knownLevelAfter(refuel: Refuel, capacityLiters: Double): Double? = when {
        refuel.fullTank -> capacityLiters
        refuel.fromEmpty -> refuel.liters.coerceIn(0.0, capacityLiters)
        else -> null
    }

    /**
     * Точні інтервали між послідовними заправками з відомим рівнем (відсортований список).
     * Спалено = рівень після початкової + долито між ними (включно з кінцевою) − рівень після кінцевої.
     * Для «повний → повний» це просто сума залитих літрів, як і раніше.
     */
    private fun intervals(sorted: List<Refuel>, steps: List<Double>, capacity: Double): List<ConsumptionInterval> {
        val result = mutableListOf<ConsumptionInterval>()
        var startLevel: Double? = null
        var liters = 0.0
        var distance = 0.0
        for ((i, refuel) in sorted.withIndex()) {
            val known = knownLevelAfter(refuel, capacity)
            if (startLevel == null) {
                startLevel = known
                continue
            }
            liters += refuel.liters
            distance += steps[i]
            if (known != null) {
                val burned = startLevel + liters - known
                // burned <= 0 — суперечливі дані (наприклад, позначено «з порожнього», а бак насправді не був порожній).
                if (distance > 0.0 && burned > 0.0) {
                    result += ConsumptionInterval(endRefuelId = refuel.id, distanceKm = distance, liters = burned)
                }
                // Рівень знову відомий — новий інтервал починається звідси.
                startLevel = known
                liters = 0.0
                distance = 0.0
            }
        }
        return result
    }

    /** Загальна середня: сума літрів усіх інтервалів / сума кілометрів × 100. */
    fun averageConsumption(intervals: List<ConsumptionInterval>): Double? {
        val distance = intervals.sumOf { it.distanceKm }
        if (intervals.isEmpty() || distance <= 0.0) return null
        return intervals.sumOf { it.liters } / distance * 100.0
    }

    /**
     * Залишок у баку одразу після останньої заправки.
     *
     * Відлік іде від останньої заправки з відомим рівнем: до повного (бак = об'єм) або
     * з порожнього бака (бак = залиті літри). Якщо таких не було — від початкового залишку
     * на момент першої заправки. Між заправками пальне
     * списується за середньою витратою. Результат завжди в межах [0; об'єм бака].
     * null — якщо між заправками були пробіги, а середньої витрати ще немає.
     */
    private fun fuelAfterLastRefuel(
        sorted: List<Refuel>,
        steps: List<Double>,
        settings: TankSettings,
        average: Double?,
    ): Double? {
        if (sorted.isEmpty()) return null
        val capacity = settings.capacityLiters
        val lastKnownIndex = sorted.indexOfLast { knownLevelAfter(it, capacity) != null }

        var level: Double
        val startIndex: Int
        if (lastKnownIndex >= 0) {
            level = knownLevelAfter(sorted[lastKnownIndex], capacity)!!
            startIndex = lastKnownIndex + 1
        } else {
            level = (settings.initialFuelLiters + sorted.first().liters).coerceIn(0.0, capacity)
            startIndex = 1
        }

        for (i in startIndex until sorted.size) {
            val distance = steps[i]
            if (distance > 0.0) {
                if (average == null) return null
                level = (level - distance * average / 100.0).coerceAtLeast(0.0)
            }
            level = (level + sorted[i].liters).coerceIn(0.0, capacity)
        }
        return level
    }

    /**
     * Показник лічильника після [distanceKm] км від [startKm]
     * (з урахуванням обнулення, якщо лічильник обнуляється).
     */
    fun odometerAfter(startKm: Double, distanceKm: Double, odometerRolloverKm: Double): OdometerReading {
        val raw = startKm + distanceKm.coerceAtLeast(0.0)
        if (odometerRolloverKm <= 0.0) return OdometerReading(raw, 0)
        val resets = kotlin.math.floor(raw / odometerRolloverKm).toInt()
        return OdometerReading(raw - resets * odometerRolloverKm, resets)
    }

    /** Запас ходу на заданому залишку, км. */
    fun rangeKm(fuelLiters: Double?, average: Double?): Double? {
        if (fuelLiters == null || average == null || average <= 0.0) return null
        return fuelLiters / average * 100.0
    }

    /** Залишок і запас ходу після того, як від останньої заправки проїхано [distanceKm]. */
    fun estimateByDistance(stats: FuelStats, distanceKm: Double): Estimate {
        if (!stats.hasEntries) return Estimate.NoEntries
        if (distanceKm.isNaN() || distanceKm.isInfinite()) return Estimate.Invalid(InputError.NOT_A_NUMBER)
        if (distanceKm < 0.0) return Estimate.Invalid(InputError.NEGATIVE)
        val average = stats.averageConsumption
        val fuelAfter = stats.fuelAfterLastRefuel
        if (average == null || fuelAfter == null) return Estimate.NotEnoughData

        val fuelLeft = (fuelAfter - distanceKm * average / 100.0).coerceIn(0.0, stats.capacityLiters)
        val range = rangeKm(fuelLeft, average) ?: 0.0
        val rollover = stats.odometerRolloverKm
        val emptyAt = stats.lastOdometerKm?.let { last ->
            val current = odometerAfter(last, distanceKm, rollover)
            odometerAfter(current.km, range, rollover)
        }
        return Estimate.Ok(
            distanceKm = distanceKm,
            fuelLeftLiters = fuelLeft,
            rangeKm = range,
            capacityLiters = stats.capacityLiters,
            emptyAtOdometer = emptyAt,
        )
    }

    /** Те саме, але за поточним показником лічильника. */
    fun estimateByOdometer(stats: FuelStats, currentOdometerKm: Double): Estimate {
        val last = stats.lastOdometerKm ?: return Estimate.NoEntries
        if (currentOdometerKm.isNaN() || currentOdometerKm.isInfinite()) {
            return Estimate.Invalid(InputError.NOT_A_NUMBER)
        }
        if (currentOdometerKm < 0.0) return Estimate.Invalid(InputError.NEGATIVE)
        val rollover = stats.odometerRolloverKm
        if (rollover > 0.0) {
            if (currentOdometerKm >= rollover) {
                return Estimate.Invalid(InputError.ODOMETER_ABOVE_ROLLOVER, limitKm = rollover)
            }
        } else if (currentOdometerKm < last) {
            return Estimate.Invalid(InputError.ODOMETER_BELOW_LAST_REFUEL, limitKm = last)
        }
        return estimateByDistance(stats, distanceKm(last, currentOdometerKm, rollover))
    }
}
