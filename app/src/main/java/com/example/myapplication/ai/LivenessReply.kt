package com.example.myapplication.ai

import android.os.Parcel
import android.os.Parcelable

/**
 * 活体检测的 IPC 返回值。
 *
 * 由服务进程填充，通过 Binder 回传给主进程。
 */
class LivenessReply() : Parcelable {

    /** 客户端分配的请求编号，服务端原样回填，便于对账。 */
    var requestId: Long = 0L

    /** 处理该请求的服务进程 PID。 */
    var servicePid: Int = 0

    /** 服务进程开始处理时的时间戳（elapsedRealtime）。 */
    var handledAtMs: Long = 0L

    /** 服务端推理耗时（毫秒），不含 IPC 传输。 */
    var inferenceMs: Float = 0f

    var isLive: Boolean = false

    var predictedClass: Int = 0

    var liveScore: Float = 0f

    var attackScore: Float = 0f

    var probabilities: FloatArray = FloatArray(0)

    /** 非空表示本次请求失败，内容为错误信息。 */
    var error: String? = null

    constructor(source: Parcel) : this() {

        requestId = source.readLong()
        servicePid = source.readInt()
        handledAtMs = source.readLong()
        inferenceMs = source.readFloat()
        isLive = source.readInt() != 0
        predictedClass = source.readInt()
        liveScore = source.readFloat()
        attackScore = source.readFloat()
        probabilities = source.createFloatArray() ?: FloatArray(0)
        error = source.readString()
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {

        dest.writeLong(requestId)
        dest.writeInt(servicePid)
        dest.writeLong(handledAtMs)
        dest.writeFloat(inferenceMs)
        dest.writeInt(if (isLive) 1 else 0)
        dest.writeInt(predictedClass)
        dest.writeFloat(liveScore)
        dest.writeFloat(attackScore)
        dest.writeFloatArray(probabilities)
        dest.writeString(error)
    }

    override fun describeContents(): Int = 0

    companion object {

        @JvmField
        val CREATOR: Parcelable.Creator<LivenessReply> =
            object : Parcelable.Creator<LivenessReply> {

                override fun createFromParcel(source: Parcel): LivenessReply =
                    LivenessReply(source)

                override fun newArray(size: Int): Array<LivenessReply?> =
                    arrayOfNulls(size)
            }
    }
}
