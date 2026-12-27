package com.example.tripexecutor.data

import java.math.BigDecimal
import java.util.Currency
import java.util.Locale

/**
 * Existing trips, backup files, rates and change logs always use hundredths
 * of the named currency. ISO precision controls entry and display only.
 * Never change the stored scale when opening a zero- or three-digit currency.
 */
fun minorUnitDigits(currency:String):Int =
    Currency.getInstance(currency.trim().uppercase(Locale.ROOT)).defaultFractionDigits
        .also{require(it in 0..4){"不支持该币种的计价单位"}}

fun moneyAmount(minor:Long,currency:String):String {
    val digits=runCatching{minorUnitDigits(currency)}.getOrDefault(2)
    val value=BigDecimal.valueOf(minor,2)
    // Old rows sometimes contain a fractional yen. Show it exactly so editing
    // another field can never silently discard the original remainder.
    return value.setScale(maxOf(digits,value.stripTrailingZeros().scale())).toPlainString()
}

private val literalMoney=Regex("""[+-]?(?:\d{1,18}(?:\.\d{0,12})?|\.\d{1,12})""")
fun moneyMinor(text:String,currency:String):Long? {
    val raw=text.trim()
    if(!literalMoney.matches(raw))return null
    return runCatching{
        val value=BigDecimal(raw)
        val digits=minorUnitDigits(currency)
        require(value.stripTrailingZeros().scale()<=digits)
        value.movePointRight(2).longValueExact()
    }.getOrNull()
}
