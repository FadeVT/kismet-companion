package com.fadevt.kismetcompanion

data class KismetDataSource(
    val uuid: String,
    val name: String,
    val interfaceName: String,
    val captureInterface: String,
    val hardware: String,
    val running: Boolean,
    val paused: Boolean,
    val inError: Boolean,
    val errorReason: String,
    val hopping: Boolean,
    val channel: String,
    val hopChannels: List<String>,
    val hopRate: Double,
    val packets: Long,
    val errorPackets: Long,
)
