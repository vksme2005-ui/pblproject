package com.example.twinviewgraphics.graphics

import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.sqrt

class MotorGLSurfaceView(context: Context) : GLSurfaceView(context) {

    private val motorRenderer = MotorRenderer()

    private var previousX = 0f
    private var previousY = 0f
    private var downX = 0f
    private var downY = 0f
    private var previousDistance = 0f
    private var isDragging = false

    var onComponentSelected: ((String, String) -> Unit)? = null

    init {
        setEGLContextClientVersion(2)
        setRenderer(motorRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        isClickable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                previousX = event.x
                previousY = event.y
                downX = event.x
                downY = event.y
                previousDistance = 0f
                isDragging = false
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    previousDistance = getDistance(event)
                    isDragging = true
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val newDistance = getDistance(event)
                    if (previousDistance > 0f && newDistance > 0f) {
                        // Use a distance ratio for smooth, predictable pinch zoom.
                        val zoomFactor = newDistance / previousDistance
                        queueEvent {
                            motorRenderer.zoom =
                                (motorRenderer.zoom * zoomFactor).coerceIn(0.5f, 2.5f)
                            requestRender()
                        }
                    }
                    previousDistance = newDistance
                    isDragging = true
                } else if (event.pointerCount == 1) {
                    val dx = event.x - previousX
                    val dy = event.y - previousY

                    if (abs(event.x - downX) > 10f || abs(event.y - downY) > 10f) {
                        isDragging = true
                    }

                    if (isDragging) {
                        queueEvent {
                            motorRenderer.angleY += dx * 0.5f
                            motorRenderer.angleX += dy * 0.5f
                            requestRender()
                        }
                    }
                    previousX = event.x
                    previousY = event.y
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                previousDistance = 0f
                // Avoid a jump if the remaining finger continues dragging.
                val remainingIndex = if (event.actionIndex == 0) 1 else 0
                if (remainingIndex < event.pointerCount) {
                    previousX = event.getX(remainingIndex)
                    previousY = event.getY(remainingIndex)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    val tapX = event.x
                    val tapY = event.y
                    queueEvent {
                        val component = motorRenderer.pickComponent(tapX, tapY)
                        motorRenderer.selectedComponent = component
                        post {
                            if (component != null) {
                                onComponentSelected?.invoke(
                                    component,
                                    getComponentDescription(component)
                                )
                            } else {
                                onComponentSelected?.invoke(
                                    "No component selected",
                                    "Tap directly on a visible motor component."
                                )
                            }
                        }
                        requestRender()
                    }
                }
                previousDistance = 0f
                isDragging = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                previousDistance = 0f
                isDragging = false
                return true
            }
        }
        return true
    }

    private fun getDistance(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return sqrt(dx * dx + dy * dy)
    }

    private fun getComponentDescription(component: String): String {
        return when (component) {
            "Motor Shaft" -> "The shaft transfers mechanical power from the motor to the connected machine."
            "Terminal Box" -> "The terminal box contains electrical connection terminals used to connect the motor to its power supply."
            "Front Cover" -> "The front cover protects the front-side internal motor components."
            "Motor Housing" -> "The motor housing protects the internal parts and includes cooling fins that help dissipate heat."
            "Rear Cover" -> "The rear cover protects the rear side of the motor, including the rear ventilation guard."
            "Mounting Feet" -> "The mounting feet support the motor and allow it to be fixed to a base."
            else -> "Motor component."
        }
    }

    /** Slider: separates only the currently selected component. */
    fun setExplodedAmount(amount: Float) {
        queueEvent {
            motorRenderer.explodedAmount = amount.coerceIn(0f, 1f)
            requestRender()
        }
    }

    /** Button: separates all movable components together. */
    fun setExplodeAllAmount(amount: Float) {
        queueEvent {
            motorRenderer.explodeAllAmount = amount.coerceIn(0f, 1f)
            requestRender()
        }
    }

    /** Resets both selected-component and all-component explosion. */
    fun assembleAll() {
        queueEvent {
            motorRenderer.explodedAmount = 0f
            motorRenderer.explodeAllAmount = 0f
            requestRender()
        }
    }

    /** Starts the visual motor animation. This does not control real hardware. */
    fun startMotor() {
        queueEvent {
            motorRenderer.motorRunning = true
            requestRender()
        }
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /** Stops the visual motor animation. */
    fun stopMotor() {
        queueEvent {
            motorRenderer.motorRunning = false
            requestRender()
        }
        renderMode = RENDERMODE_WHEN_DIRTY
        requestRender()
    }

    fun zoomIn() {
        queueEvent {
            motorRenderer.zoom = (motorRenderer.zoom * 1.15f).coerceAtMost(2.5f)
            requestRender()
        }
    }

    fun zoomOut() {
        queueEvent {
            motorRenderer.zoom = (motorRenderer.zoom / 1.15f).coerceAtLeast(0.5f)
            requestRender()
        }
    }
}
