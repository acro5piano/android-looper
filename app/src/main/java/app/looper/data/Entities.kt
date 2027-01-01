package app.looper.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A lossless PCM file in app-private storage. May be shared by several sessions (older data). */
@Entity(tableName = "audio_assets")
data class AudioAssetEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val sampleRate: Int,
    val frameCount: Long,
    val channelCount: Int,
    val createdAt: Long,
)

@Entity(tableName = "sessions", indices = [Index("practiceDate"), Index("backingAssetId")])
data class SessionEntity(
    @PrimaryKey val id: String,
    val practiceDate: Long,
    val title: String,
    val notes: String,
    val backingAssetId: String?,
    val loopStartFrame: Long,
    val loopEndFrame: Long,
    val backingEnabled: Boolean,
    val backingGain: Float,
    val nextTakeNumber: Int,
    val updatedAt: Long,
    /** Name of the first layer (the recording that sets the loop length); blank means "Layer 1". */
    val backingName: String = "",
)

@Entity(
    tableName = "takes",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId"), Index("assetId")],
)
data class TakeEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val number: Int,
    val name: String,
    val createdAt: Long,
    val notes: String,
    val assetId: String,
    /** Timeline position (backing frames) of the first recorded frame. */
    val startFrame: Long,
    val frameCount: Long,
    /** Loop length while recording; a take longer than this spans several passes of the loop. */
    val passFrames: Long,
    /** Song cycle (mod its passes) at which the take's first pass plays. */
    val phase: Int,
    val gain: Float,
    val enabled: Boolean,
    /** Latency correction that was applied while recording, for reference only. */
    val latencyCompensationFrames: Long,
    val sampleRate: Int,
)

data class SessionSummaryRow(
    @Embedded val session: SessionEntity,
    val backingFrames: Long?,
    val backingSampleRate: Int?,
    val takeCount: Int,
    val takeText: String?,
)
