package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class NoteItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val content: String = "",
    val done: Boolean = false,
    val category: String = "Personal",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ActionLogItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val actionType: String = "",
    val title: String = "",
    val summary: String = "",
    val statusLabel: String = "",
    val success: Boolean = true,
    val actionJson: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

sealed interface CloudListState<out T> {
    data object Loading : CloudListState<Nothing>
    data class Success<T>(val data: T) : CloudListState<T>
    data class Error(val message: String) : CloudListState<Nothing>
}
