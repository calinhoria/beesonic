package com.beesonic.client.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.beesonic.client.ui.C
import com.beesonic.client.ui.components.app
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(onDone: () -> Unit) {
    val a = app(); val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(a.prefs.server.ifEmpty { "https://" }) }
    var user by remember { mutableStateOf(a.prefs.user) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = C.accent, unfocusedBorderColor = Color(0xFF3F3F46), cursorColor = C.accent)

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2E1065), C.bg, C.bg))).systemBarsPadding().imePadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(com.beesonic.client.R.drawable.logo), null, Modifier.size(88.dp))
            Spacer(Modifier.height(20.dp))
            Text("Welcome to BeeSonic", style = MaterialTheme.typography.headlineMedium, color = C.text)
            Text("Connect to your OpenSubsonic server", color = C.muted, modifier = Modifier.padding(top = 4.dp, bottom = 28.dp))
            OutlinedTextField(server, { server = it }, label = { Text("Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), placeholder = { Text("https://music.example.com") })
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            error?.let { Text(it, color = Color(0xFFF87171), modifier = Modifier.padding(top = 12.dp)) }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            var s = server.trim().trimEnd('/')
                            if (!s.startsWith("http")) s = "http://$s"
                            a.api.login(s, user.trim(), pass)
                            a.connect.stop(); a.connect.start(); a.bindService()
                            onDone()
                        } catch (e: Exception) { error = e.message ?: "Could not sign in" }
                        busy = false
                    }
                },
                enabled = !busy && server.length > 8 && user.isNotBlank() && pass.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(52.dp), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = C.accent, contentColor = Color.White),
            ) { if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp) else Text("Sign in", style = MaterialTheme.typography.labelLarge) }
        }
    }
}
