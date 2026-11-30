package com.aure.clustertune.data

internal fun parseGovernorNames(raw: String?): List<String> = raw.orEmpty().split(Regex("\\s+"))
    .filter { Regex("[A-Za-z0-9_-]{1,64}").matches(it) }.distinct().take(64)
