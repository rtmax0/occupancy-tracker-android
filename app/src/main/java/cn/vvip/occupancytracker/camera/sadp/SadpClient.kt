package cn.vvip.occupancytracker.camera.sadp

data class SadpCamera(val serial: String, val model: String, val host: String, val activated: Boolean)

class SadpException(val userMessage: String) : Exception(userMessage)

interface SadpClient {
    suspend fun discover(): List<SadpCamera>
    suspend fun activate(camera: SadpCamera, password: String): SadpCamera
}
