package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.seilent.funekit.screens.host.PhoneSession

val noPhone: StateFlow<PhoneSession?> = MutableStateFlow<PhoneSession?>(null).asStateFlow()
