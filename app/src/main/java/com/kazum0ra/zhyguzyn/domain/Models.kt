package com.kazum0ra.zhyguzyn.domain

import java.time.LocalDate

/** Одна заправка. Доменна модель, не залежить від Room. */
data class Refuel(
    val id: Long,
    val date: LocalDate,
    val odometerKm: Double,
    val liters: Double,
    val fullTank: Boolean,
    /**
     * Заправка з порожнього бака: перед нею пального не було зовсім
     * (машина заглохла або ви доїхали «до нуля»). Залишок після неї точно відомий —
     * це залиті літри, тож від неї теж можна точно рахувати витрату.
     */
    val fromEmpty: Boolean = false,
)

/** Як визначати середню витрату. */
enum class ConsumptionMode {
    /** Автоматично із заправок (а норма з налаштувань — лише поки даних замало). */
    AUTO,

    /** Завжди використовувати задану в налаштуваннях норму витрати. */
    MANUAL,
}

/** Налаштування бака та лічильника пробігу. */
data class TankSettings(
    val capacityLiters: Double,
    val initialFuelLiters: Double,
    /**
     * Після якого значення лічильник обнуляється (наприклад, 1000 для лічильника 0–999,9).
     * 0 — лічильник не обнуляється (звичайний одометр).
     */
    val odometerRolloverKm: Double = 0.0,
    /**
     * Власна норма витрати, л/100 км. Використовується, поки даних із заправок замало.
     * 0 — не задано.
     */
    val manualConsumption: Double = 0.0,
    /** Рахувати витрату автоматично чи завжди брати [manualConsumption]. */
    val consumptionMode: ConsumptionMode = ConsumptionMode.AUTO,
) {
    val hasRollover: Boolean get() = odometerRolloverKm > 0.0

    companion object {
        val DEFAULT = TankSettings(capacityLiters = 50.0, initialFuelLiters = 0.0, odometerRolloverKm = 1000.0)
    }
}

/**
 * Точний інтервал між двома заправками, після яких рівень у баку відомий:
 * «до повного» (бак = об'єм) або «з порожнього бака» (бак = залиті літри).
 */
data class ConsumptionInterval(
    /** Заправка (до повного або з порожнього бака), якою завершується інтервал. */
    val endRefuelId: Long,
    /** Пройдено км (з урахуванням обнулення лічильника). */
    val distanceKm: Double,
    /** Спалено пального за інтервал, л. */
    val liters: Double,
) {
    val litersPer100Km: Double get() = liters / distanceKm * 100.0
}

/** Звідки взято середню витрату. */
enum class ConsumptionSource {
    /** Точний метод: між заправками до повного та/або з порожнього бака. */
    FULL_TO_FULL,

    /** Приблизно: усі залиті літри (крім першої заправки) / весь пробіг. */
    ALL_REFUELS,

    /** Норма витрати з налаштувань (поки даних із заправок замало). */
    MANUAL,

    /** Задана вручну норма — обрано в налаштуваннях замість автоматичного розрахунку. */
    FIXED,
}

/** Результат розрахунку за всіма заправками. */
data class FuelStats(
    val capacityLiters: Double,
    /** Значення, після якого лічильник обнуляється; 0 — не обнуляється. */
    val odometerRolloverKm: Double,
    val refuelCount: Int,
    /** Весь пробіг від першої до останньої заправки, км. */
    val totalDistanceKm: Double = 0.0,
    /** Усього залито пального, л. */
    val totalLiters: Double = 0.0,
    /** Показник лічильника на момент останньої заправки. */
    val lastOdometerKm: Double?,
    val intervals: List<ConsumptionInterval>,
    /** Витрата за останній інтервал, л/100 км; null — даних замало. */
    val lastIntervalConsumption: Double?,
    /** Середня витрата, л/100 км; null — даних замало і норму не задано. */
    val averageConsumption: Double?,
    /** Яким способом отримано [averageConsumption]; null — якщо її немає. */
    val consumptionSource: ConsumptionSource?,
    /**
     * Витрата, розрахована за заправками (точні інтервали або приблизно за всіма),
     * незалежно від обраного режиму. null — даних замало.
     */
    val measuredConsumption: Double? = null,
    /** Залишок одразу після останньої заправки, л; null — неможливо оцінити. */
    val fuelAfterLastRefuel: Double?,
) {
    /** Запас ходу на залишку після останньої заправки, км. */
    val rangeKm: Double?
        get() = FuelCalculator.rangeKm(fuelAfterLastRefuel, averageConsumption)

    /** Орієнтовний показник лічильника, коли пальне закінчиться. */
    val emptyAtOdometer: OdometerReading?
        get() {
            val last = lastOdometerKm ?: return null
            val range = rangeKm ?: return null
            return FuelCalculator.odometerAfter(last, range, odometerRolloverKm)
        }

    val hasEntries: Boolean get() = refuelCount > 0

    /** Витрата інтервалу, що завершується заправкою з цим id (для історії). */
    fun consumptionEndingAt(refuelId: Long): Double? =
        intervals.firstOrNull { it.endRefuelId == refuelId }?.litersPer100Km
}

/**
 * Показник лічильника.
 * @param resets скільки разів лічильник обнулиться, поки дійде до цього значення
 */
data class OdometerReading(val km: Double, val resets: Int)

/** Результат швидкого розрахунку на екрані «Прикинути». */
sealed interface Estimate {
    data class Ok(
        val distanceKm: Double,
        val fuelLeftLiters: Double,
        val rangeKm: Double,
        val capacityLiters: Double,
        /** Орієнтовний показник лічильника, коли пальне закінчиться. */
        val emptyAtOdometer: OdometerReading? = null,
    ) : Estimate

    /** Ще немає жодної заправки. */
    data object NoEntries : Estimate

    /** Замало даних для середньої витрати. */
    data object NotEnoughData : Estimate

    data class Invalid(val error: InputError, val limitKm: Double? = null) : Estimate
}

/** Помилки вводу. Тексти для користувача — у ресурсах (див. ui/components/Errors.kt). */
enum class InputError {
    EMPTY,
    NOT_A_NUMBER,
    MUST_BE_POSITIVE,
    NEGATIVE,
    /** Пробіг менший за пробіг попередньої заправки. */
    ODOMETER_LESS_THAN_PREVIOUS,
    /** Пробіг більший за пробіг наступної (за датою) заправки. */
    ODOMETER_GREATER_THAN_NEXT,
    /** Поточний пробіг менший за пробіг останньої заправки. */
    ODOMETER_BELOW_LAST_REFUEL,
    /** Показник більший за межу, на якій лічильник обнуляється. */
    ODOMETER_ABOVE_ROLLOVER,
    EXCEEDS_TANK,
    TOO_LARGE,
}
