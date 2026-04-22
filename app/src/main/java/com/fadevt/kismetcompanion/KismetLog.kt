package com.fadevt.kismetcompanion

data class KismetLogDriver(
    val logClass: String,
    val name: String,
    val description: String,
    val singleton: Boolean,
)

data class KismetActiveLog(
    val uuid: String,
    val logClass: String,
    val path: String,
    val description: String,
    val open: Boolean,
)
