package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** A template with how many items it holds, for the list (PLAN-13). */
data class DayTemplateSummary(val id: String, val name: String, val items: Int)

/** A template's item with the catalog item's title, for the template editor (PLAN-13). */
data class TemplateItemWithTitle(
    @Embedded val row: DayTemplateItemEntity,
    val title: String,
)

/** PLAN-13: day templates. */
@Dao
interface TemplateDao {
    @Query(
        """
        SELECT t.id, t.name, COUNT(i.itemId) AS items FROM day_template t
        LEFT JOIN day_template_item i ON i.templateId = t.id
        GROUP BY t.id ORDER BY t.createdAtMillis
        """,
    )
    fun observeTemplates(): Flow<List<DayTemplateSummary>>

    @Query("SELECT * FROM day_template_item WHERE templateId = :templateId ORDER BY sortOrder")
    suspend fun items(templateId: String): List<DayTemplateItemEntity>

    @Query(
        """
        SELECT t.*, i.title FROM day_template_item t JOIN item i ON i.id = t.itemId
        WHERE t.templateId = :templateId ORDER BY t.sortOrder
        """,
    )
    suspend fun itemsWithTitles(templateId: String): List<TemplateItemWithTitle>

    @Query("DELETE FROM day_template_item WHERE templateId = :templateId")
    suspend fun deleteItems(templateId: String)

    @Upsert
    suspend fun upsertTemplate(template: DayTemplateEntity)

    @Insert
    suspend fun insertItems(items: List<DayTemplateItemEntity>)

    @Query("UPDATE day_template SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("DELETE FROM day_template WHERE id = :id")
    suspend fun delete(id: String)
}
