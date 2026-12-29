package dev.rw.console

internal val uuidPattern=Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")
internal val jobIdPattern=Regex("[A-Za-z0-9_-]{1,128}")
internal val hexColorPattern=Regex("#[0-9a-fA-F]{3,8}")
