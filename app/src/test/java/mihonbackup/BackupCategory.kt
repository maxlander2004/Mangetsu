package mihonbackup

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class BackupCategory(
    @ProtoNumber(1) var name: String = "",
    @ProtoNumber(2) var order: Int = 0,
    @ProtoNumber(3) var flags: Int = 0,
)
