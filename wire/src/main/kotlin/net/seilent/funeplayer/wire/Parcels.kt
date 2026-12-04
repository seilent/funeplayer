package net.seilent.funeplayer.wire

import android.os.Parcel
import android.os.Parcelable
import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.PlayerState

class CallP(val value: Call) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeCall(value)

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<CallP> = object : Parcelable.Creator<CallP> {
            override fun createFromParcel(source: Parcel) = CallP(source.readCall())

            override fun newArray(size: Int) = arrayOfNulls<CallP>(size)
        }
    }
}

class ReplyP(val value: Reply) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeReply(value)

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<ReplyP> = object : Parcelable.Creator<ReplyP> {
            override fun createFromParcel(source: Parcel) = ReplyP(source.readReply())

            override fun newArray(size: Int) = arrayOfNulls<ReplyP>(size)
        }
    }
}

class StateP(val value: PlayerState) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeState(value)

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<StateP> = object : Parcelable.Creator<StateP> {
            override fun createFromParcel(source: Parcel) = StateP(source.readState())

            override fun newArray(size: Int) = arrayOfNulls<StateP>(size)
        }
    }
}

class EventP(val value: EngineEvent) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeEvent(value)

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<EventP> = object : Parcelable.Creator<EventP> {
            override fun createFromParcel(source: Parcel) = EventP(source.readEvent())

            override fun newArray(size: Int) = arrayOfNulls<EventP>(size)
        }
    }
}

class ItemP(val value: Item) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeItem(value)

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<ItemP> = object : Parcelable.Creator<ItemP> {
            override fun createFromParcel(source: Parcel) = ItemP(source.readItem())

            override fun newArray(size: Int) = arrayOfNulls<ItemP>(size)
        }
    }
}
