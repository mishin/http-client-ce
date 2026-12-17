package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.util.concurrent.ConcurrentHashMap

object HttpGlobalVariablesService {
    private val GLOBAL_VARS_KEY = Key.create<ConcurrentHashMap<String, String>>("http.client.ce.global.vars")

    private fun getMap(project: Project): ConcurrentHashMap<String, String> {
        var map = project.getUserData(GLOBAL_VARS_KEY)
        if (map == null) {
            map = ConcurrentHashMap()
            project.putUserData(GLOBAL_VARS_KEY, map)
        }
        return map
    }

    fun set(project: Project, key: String, value: String) {
        if (key.isNotBlank()) {
            getMap(project)[key.trim()] = value
        }
    }

    fun get(project: Project, key: String): String? = getMap(project)[key]

    fun getAll(project: Project): Map<String, String> = getMap(project).toMap()

    fun size(project: Project): Int = getMap(project).size

    fun remove(project: Project, key: String) {
        getMap(project).remove(key)
    }

    fun clear(project: Project) {
        getMap(project).clear()
    }

    fun replaceAll(project: Project, newEntries: Map<String, String>) {
        val map = getMap(project)
        map.clear()
        for ((k, v) in newEntries) {
            val cleanKey = k.trim()
            if (cleanKey.isNotEmpty()) {
                map[cleanKey] = v
            }
        }
    }

        fun clear(project: Project, key: String) {
        getMap(project).remove(key)
    }

    fun clearAll(project: Project) {
        getMap(project).clear()
    }

}
