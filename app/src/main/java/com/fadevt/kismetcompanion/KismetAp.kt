package com.fadevt.kismetcompanion

data class KismetAp(
    val bssid: String,
    val ssid: String,
    val signalDbm: Int?,
    val channel: String,
    val frequencyKhz: Long,
    val manuf: String,
    val crypt: String,
    val lastTime: Long,
    val deviceType: String = "",
)
