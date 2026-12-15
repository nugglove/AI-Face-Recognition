package com.example.myapplication.ai

import android.os.Parcel
import android.os.Parcelable

/**
 * 特征提取的 IPC 返回值。
 */
class FeatureReply() : Parcelable {

    var requestId: Long = 0L

    var servicePid: Int = 0

    var handledAtMs: Long = 0L

    /** 服务端推理耗时（毫秒），不含 IPC 传输。 */
    var inferenceMs: Float = 0f

    /** 512 维人脸特征。 */
    var feature: FloatArray = FloatArray(0)

    /** 非空表示本次请求失败。 */
    var error: String? = null

    constructor(source: Parcel) : this() {

        requestId = source.readLong()
        servicePid = source.readInt()
        handledAtMs = source.readLong()
        inferenceMs = source.readFloat()
        feature = source.createFloatArray() ?: FloatArray(0)
        error = source.readString()
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {

        dest.writeLong(requestId)
        dest.writeInt(servicePid)
        dest.writeLong(handledAtMs)
        dest.writeFloat(inferenceMs)
        dest.writeFloatArray(feature)
        dest.writeString(error)
    }

    override fun describeContents(): Int = 0

    companion object {

        @JvmField
        val CREATOR: Parcelable.Creator<FeatureReply> =
            object : Parcelable.Creator<FeatureReply> {

                override fun createFromParcel(source: Parcel): FeatureReply =
                    FeatureReply(source)

                override fun newArray(size: Int): Array<FeatureReply?> =
                    arrayOfNulls(size)
            }
    }
}
