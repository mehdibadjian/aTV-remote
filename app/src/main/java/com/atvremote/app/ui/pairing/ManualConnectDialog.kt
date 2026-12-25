package com.atvremote.app.ui.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atvremote.app.ui.theme.AtvColors
import com.atvremote.app.viewmodel.PairingUiState

@Composable
fun ManualConnectDialog(
    onConnect: (host: String, port: Int, name: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf(PairingUiState.DEFAULT_COMPANION_PORT.toString()) }
    var name by remember { mutableStateOf("") }
    var hostError by remember { mutableStateOf<String?>(null) }
    var portError by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AtvColors.Blue,
        unfocusedBorderColor = AtvColors.Hairline,
        errorBorderColor = AtvColors.Red,
        focusedTextColor = AtvColors.TextPrimary,
        unfocusedTextColor = AtvColors.TextPrimary,
        focusedLabelColor = AtvColors.Blue,
        unfocusedLabelColor = AtvColors.TextSecondary,
        cursorColor = AtvColors.Blue,
        focusedContainerColor = AtvColors.SurfaceElevated,
        unfocusedContainerColor = AtvColors.SurfaceElevated,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AtvColors.Surface,
        titleContentColor = AtvColors.TextPrimary,
        textContentColor = AtvColors.TextSecondary,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text(
                text = "Add Apple TV Manually",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Enter the IP address and Companion port shown on your network.",
                    fontSize = 13.sp,
                    color = AtvColors.TextSecondary,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                        hostError = null
                    },
                    label = { Text("IP Address or Host") },
                    placeholder = { Text("192.168.1.50", color = AtvColors.TextTertiary) },
                    singleLine = true,
                    isError = hostError != null,
                    supportingText = hostError?.let { msg -> { Text(msg, color = AtvColors.Red) } },
                    colors = fieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { value ->
                        if (value.all { it.isDigit() } && value.length <= 5) {
                            portText = value
                            portError = null
                        }
                    },
                    label = { Text("Port") },
                    singleLine = true,
                    isError = portError != null,
                    supportingText = portError?.let { msg -> { Text(msg, color = AtvColors.Red) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name (optional)") },
                    placeholder = { Text("Living Room TV", color = AtvColors.TextTertiary) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AtvColors.TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedHost = host.trim()
                    val port = portText.trim().toIntOrNull()
                    var valid = true
                    if (trimmedHost.isEmpty()) {
                        hostError = "Enter a valid IP or hostname"
                        valid = false
                    }
                    if (port == null || port !in 1..65535) {
                        portError = "Enter a port from 1 to 65535"
                        valid = false
                    }
                    if (valid && port != null) {
                        onConnect(trimmedHost, port, name.trim().ifEmpty { null })
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AtvColors.Blue,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Pair", fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
