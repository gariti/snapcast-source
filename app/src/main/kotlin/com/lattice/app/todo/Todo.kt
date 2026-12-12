package com.lattice.app.todo

import org.json.JSONArray
import org.json.JSONObject

/**
 * One todo as home-services' notes API sends it (`GET /api/todos`, NOTES.md):
 * strings, a bool and two string lists, "" when absent. [text] still carries
 * its todo.txt tokens (`+project @context due:YYYY-MM-DD`); [TodoText] turns
 * it into the words a row shows.
 */
data class Todo(
    val id: String,
    val done: Boolean = false,
    val priority: String = "",
    val created: String = "",
    val completed: String = "",
    val text: String = "",
    val projects: List<String> = emptyList(),
    val contexts: List<String> = emptyList(),
    val due: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("done", done).put("priority", priority).put("created", created)
        .put("completed", completed).put("text", text)
        .put("projects", JSONArray(projects)).put("contexts", JSONArray(contexts)).put("due", due)

    companion object {
        /** One todo; a member that is missing or of the wrong type reads as its empty value. */
        fun of(o: JSONObject): Todo = Todo(
            id = o.optString("id", ""),
            done = o.optBoolean("done", false),
            priority = o.optString("priority", ""),
            created = o.optString("created", ""),
            completed = o.optString("completed", ""),
            text = o.optString("text", ""),
            projects = strings(o.optJSONArray("projects")),
            contexts = strings(o.optJSONArray("contexts")),
            due = o.optString("due", ""),
        )

        private fun strings(a: JSONArray?): List<String> =
            if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.opt(it) as? String }
    }
}

/** The API's replies, parsed. Each throws [TodoJson.Bad] on a body that is not the contract. */
object TodoJson {
    class Bad(msg: String) : Exception(msg)

    data class Listing(val open: List<Todo>, val done: List<Todo>, val rev: String)

    private fun obj(body: String): JSONObject =
        runCatching { JSONObject(body) }.getOrElse { throw Bad("not JSON: ${body.take(80)}") }

    /** `{"todos":[…],"rev":"…"}`: the open ones first, then (with `?done=`) the recently done, newest first. */
    fun listing(body: String): Listing {
        val o = obj(body)
        val a = o.optJSONArray("todos") ?: throw Bad("no todos array")
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Todo::of) }.filter { it.id.isNotBlank() }
        return Listing(all.filter { !it.done }, all.filter { it.done }, o.optString("rev", ""))
    }

    /** `{"todo":{…}}`, the reply to add / done / undo. */
    fun one(body: String): Todo {
        val t = obj(body).optJSONObject("todo") ?: throw Bad("no todo")
        return Todo.of(t).also { if (it.id.isBlank()) throw Bad("todo without id") }
    }

    /** `{"error":"…"}`, or null when the body is not one. */
    fun error(body: String): String? = runCatching { JSONObject(body).optString("error", "").ifBlank { null } }.getOrNull()

    fun addBody(text: String, priority: String): String =
        JSONObject().put("text", text).apply { if (priority.isNotBlank()) put("priority", priority) }.toString()

    fun todos(ts: List<Todo>): JSONArray = JSONArray().also { a -> ts.forEach { a.put(it.toJson()) } }
    fun todos(a: JSONArray?): List<Todo> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Todo::of) }
}
