package com.example.twinviewgraphics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.twinviewgraphics.graphics.MotorGLSurfaceView
import com.example.twinviewgraphics.ui.theme.TwinViewGraphicsTheme

private data class InspectionInfo(
    val status: String,
    val color: Color,
    val instruction: String
)

private fun inspectionInfoFor(component: String): InspectionInfo {
    // Demo-only sample data. These values are not measured from a real motor.
    return when (component) {
        "Motor Shaft" -> InspectionInfo(
            "Needs Inspection",
            Color(0xFFFFA000),
            "Check for unusual vibration, shaft wear, and coupling alignment."
        )
        "Terminal Box" -> InspectionInfo(
            "Healthy",
            Color(0xFF2E7D32),
            "For a real inspection, isolate power first, then check terminal tightness and signs of overheating."
        )
        "Front Cover" -> InspectionInfo(
            "Healthy",
            Color(0xFF2E7D32),
            "Check that the cover is secure and has no visible cracks or damage."
        )
        "Motor Housing" -> InspectionInfo(
            "Needs Inspection",
            Color(0xFFFFA000),
            "Check the housing and cooling fins for dust buildup, corrosion, and physical damage."
        )
        "Rear Cover" -> InspectionInfo(
            "Maintenance Required",
            Color(0xFFC62828),
            "Inspect the rear fan guard for damage or blockage. Clean or repair it if required."
        )
        "Mounting Feet" -> InspectionInfo(
            "Healthy",
            Color(0xFF2E7D32),
            "Check mounting bolts and the base for looseness, cracks, or excessive vibration."
        )
        else -> InspectionInfo(
            "Not assessed",
            Color(0xFF757575),
            "Select a motor component to view its inspection guidance."
        )
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TwinViewGraphicsTheme {
                MotorViewerScreen()
            }
        }
    }
}

@Composable
fun MotorViewerScreen() {
    var selectedComponent by remember { mutableStateOf("No component selected") }
    var componentDescription by remember {
        mutableStateOf("Tap a motor component to view its details.")
    }
    var selectedExplodeAmount by remember { mutableFloatStateOf(0f) }
    var explodeAllAmount by remember { mutableFloatStateOf(0f) }
    var motorView by remember { mutableStateOf<MotorGLSurfaceView?>(null) }
    var motorRunning by remember { mutableStateOf(false) }

    val hasSelection = selectedComponent != "No component selected"
    val inspection = inspectionInfoFor(selectedComponent)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = "TwinView 3D Motor Viewer",
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Drag to rotate • Pinch to zoom • Tap a component to select",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(modifier = Modifier.height(8.dp))

        AndroidView(
            factory = { context ->
                MotorGLSurfaceView(context).apply {
                    motorView = this
                    onComponentSelected = { name, description ->
                        selectedComponent = name
                        componentDescription = description
                        selectedExplodeAmount = 0f
                        setExplodedAmount(0f)
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Motor Operation", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (motorRunning) "RUNNING" else "STOPPED",
                        color = if (motorRunning) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            motorView?.startMotor()
                            motorRunning = true
                        },
                        enabled = !motorRunning,
                        modifier = Modifier.weight(1f)
                    ) { Text("Start Motor") }
                    OutlinedButton(
                        onClick = {
                            motorView?.stopMotor()
                            motorRunning = false
                        },
                        enabled = motorRunning,
                        modifier = Modifier.weight(1f)
                    ) { Text("Stop Motor") }
                }
                Text(
                    "Visual demonstration only; these controls do not start or stop a physical motor.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { motorView?.zoomOut() }) {
                Text("− Zoom Out")
            }
            Spacer(modifier = Modifier.width(12.dp))
            Button(onClick = { motorView?.zoomIn() }) {
                Text("+ Zoom In")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text("Explode Selected Component", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (hasSelection) selectedComponent else "Select a component first",
                style = MaterialTheme.typography.bodyMedium
            )
            Text("${(selectedExplodeAmount * 100).toInt()}%")
        }
        Slider(
            value = selectedExplodeAmount,
            onValueChange = { value ->
                selectedExplodeAmount = value
                motorView?.setExplodedAmount(value)
            },
            valueRange = 0f..1f,
            enabled = hasSelection && selectedComponent != "Motor Housing"
        )

        Spacer(modifier = Modifier.height(4.dp))
        Text("Explode All Components", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("All movable components")
            Text("${(explodeAllAmount * 100).toInt()}%")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    explodeAllAmount = 1f
                    selectedExplodeAmount = 0f
                    motorView?.setExplodedAmount(0f)
                    motorView?.setExplodeAllAmount(1f)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Explode All")
            }
            OutlinedButton(
                onClick = {
                    explodeAllAmount = 0f
                    selectedExplodeAmount = 0f
                    motorView?.assembleAll()
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Assemble All")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text("Selected Component", style = MaterialTheme.typography.titleMedium)
        Text(selectedComponent, style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(4.dp))
        Text(componentDescription, style = MaterialTheme.typography.bodyMedium)

        Spacer(modifier = Modifier.height(16.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Component Health & Inspection", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = inspection.color,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = inspection.status,
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                    if (!hasSelection) {
                        Text("No component selected", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Inspection guidance", style = MaterialTheme.typography.labelLarge)
                Text(inspection.instruction, style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Demo data only — status is illustrative and is not based on live sensors or an actual inspection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
