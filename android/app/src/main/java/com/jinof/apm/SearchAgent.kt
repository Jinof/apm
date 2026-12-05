package com.jinof.apm

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class AgentSearchPlan(
    val summary: String,
    val queries: List<String>,
    val match: String,
)

data class SearchSkillInvocation(
    val query: String,
    val resultCount: Int,
)

sealed interface PhotoSearchResults {
    val photos: List<PhotoCard>
}

internal data class KeywordSearchResults(override val photos: List<PhotoCard>) : PhotoSearchResults

data class AgentSearchResult(
    val plan: AgentSearchPlan,
    val invocations: List<SearchSkillInvocation>,
    override val photos: List<PhotoCard>,
) : PhotoSearchResults

fun interface AgentPlanner {
    fun plan(request: String): AgentSearchPlan
}

interface PhotoSearchSkill {
    val name: String
    val description: String
    fun invoke(query: String, limit: Int = 50): List<PhotoCard>
}

class DatabasePhotoSearchSkill(private val database: ApmDatabase) : PhotoSearchSkill {
    override val name = "search_photos"
    override val description = "按描述、标签、结构化属性，只读搜索当前可访问照片"

    override fun invoke(query: String, limit: Int): List<PhotoCard> = database.search(query, limit)
}

class SearchAgent(
    private val planner: AgentPlanner,
    private val searchSkill: PhotoSearchSkill,
) {
    fun run(request: String): AgentSearchResult = execute(plan(request, planner), searchSkill)

    companion object {
        internal fun plan(request: String, planner: AgentPlanner): AgentSearchPlan {
            val normalized = request.trim()
            require(normalized.isNotEmpty()) { "Agent 请求不能为空" }
            require(normalized.length <= 500) { "Agent 请求最多 500 个字符" }
            return validatePlan(planner.plan(normalized))
        }

        /** Catalog refresh reuses the accepted plan without contacting the API again. */
        internal fun execute(plan: AgentSearchPlan, searchSkill: PhotoSearchSkill): AgentSearchResult {
            val executions = plan.queries.map { query -> query to searchSkill.invoke(query, 50) }
            val photos = if (plan.match == "all") intersect(executions.map { it.second }) else union(executions)
            return AgentSearchResult(plan, executions.map { SearchSkillInvocation(it.first, it.second.size) }, photos)
        }

        private fun validatePlan(candidate: AgentSearchPlan): AgentSearchPlan {
            val queries = candidate.queries.map(String::trim)
                .filter(String::isNotEmpty)
                .distinctBy { it.lowercase(Locale.ROOT) }
            require(queries.size in 1..4) { "Agent 必须规划 1 到 4 个搜索词" }
            require(queries.all { it.length <= 80 }) { "单个搜索词最多 80 个字符" }
            require(candidate.match == "all" || candidate.match == "any") { "Agent match 必须是 all 或 any" }
            return candidate.copy(
                summary = candidate.summary.trim().take(200).ifEmpty { "已规划本地搜索" },
                queries = queries,
            )
        }

        private fun intersect(groups: List<List<PhotoCard>>): List<PhotoCard> {
            if (groups.isEmpty()) return emptyList()
            val requiredIds = groups.drop(1)
                .map { group -> group.mapTo(mutableSetOf(), PhotoCard::photoId) }
            return groups.first().filter { photo -> requiredIds.all { photo.photoId in it } }
                .distinctBy(PhotoCard::photoId)
        }

        private fun union(executions: List<Pair<String, List<PhotoCard>>>): List<PhotoCard> =
            executions.flatMap { it.second }.distinctBy(PhotoCard::photoId)
    }
}

class ApiSearchPlanner(
    candidateConfig: InferenceConfig,
) : AgentPlanner, java.io.Closeable {
    private val api = ExternalApiClient(candidateConfig, readTimeoutMillis = 90_000)

    override fun close() = api.close()

    override fun plan(request: String): AgentSearchPlan {
        val prompt = """你是一个最小化的私人相册搜索 Agent。你只有一个只读工具 search_photos，能按一个短关键词搜索中文描述、标签、天色、天空、物体与数量、人物外观、动作、场景、天气、可见文字。
把用户请求拆成 1 到 4 个原子搜索词。所有条件必须同时满足时 match=all；任一条件即可时 match=any。不要规划扫描、标注、删除、移动或修改操作，不要猜测人物或宠物身份。
用户请求：$request"""
        val parsed = api.complete(ExternalApiClient.request(
            api.config.modelName,
            JSONArray().put(JSONObject().put("role", "user").put("content", prompt)),
            "photo_search_plan",
            planSchema(),
        ))
        try {
            require(parsed.keys().asSequence().toSet() == setOf("summary", "queries", "match"))
            require(parsed.get("summary") is String && parsed.get("match") is String)
            val queries = parsed.getJSONArray("queries").let { array ->
                List(array.length()) { index ->
                    val value = array.get(index)
                    require(value is String)
                    value
                }
            }
            return AgentSearchPlan(parsed.getString("summary"), queries, parsed.getString("match"))
        } catch (_: Exception) {
            throw IllegalStateException("API 返回的搜索计划不符合约定")
        }
    }

    private fun planSchema(): JSONObject = JSONObject()
        .put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("summary", JSONObject().put("type", "string"))
                .put(
                    "queries",
                    JSONObject()
                        .put("type", "array")
                        .put("items", JSONObject().put("type", "string"))
                        .put("minItems", 1)
                        .put("maxItems", 4),
                )
                .put("match", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "any")))),
        )
        .put("required", JSONArray(listOf("summary", "queries", "match")))
        .put("additionalProperties", false)
}
