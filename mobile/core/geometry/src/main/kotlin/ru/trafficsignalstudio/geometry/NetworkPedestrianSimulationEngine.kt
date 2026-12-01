package ru.trafficsignalstudio.geometry

import ru.trafficsignalstudio.model.PedestrianNetworkEdge
import ru.trafficsignalstudio.model.PedestrianOdDemand
import ru.trafficsignalstudio.model.RoadNetwork
import kotlin.math.max
import kotlin.math.min

data class NetworkPedestrianSnapshot(
    val timeSeconds: Double,
    val pedestrians: List<NetworkPedestrianState>,
    val waitingAtCrossings: Int,
    val completedTrips: Int,
    val totalActivePedestrians: Int = pedestrians.size
)

data class NetworkPedestrianState(
    val id: Long,
    val demandId: String,
    val edgeId: String,
    val fromNodeId: String,
    val toNodeId: String,
    val positionMeters: Double,
    val progress: Double,
    val speedMetersPerSecond: Double,
    val waiting: Boolean,
    val routeEdgeIds: List<String>
)

data class PedestrianOdMetric(
    val demandId: String,
    val generated: Int,
    val completed: Int,
    val waitingAtEnd: Int,
    val averageTravelTimeSeconds: Double,
    val averageWaitingSeconds: Double,
    val unreachable: Boolean
)

data class NetworkPedestrianSimulationResult(
    val durationSeconds: Int,
    val totalGenerated: Int,
    val totalCompleted: Int,
    val totalWaitingAtEnd: Int,
    val maximumWaitingAtCrossings: Int,
    val averageTravelTimeSeconds: Double,
    val averageWaitingSeconds: Double,
    val snapshots: List<NetworkPedestrianSnapshot>,
    val demandMetrics: List<PedestrianOdMetric>,
    val diagnostics: List<String>
)

/**
 * Network-wide pedestrian microsimulation on an explicit sidewalk/crossing graph.
 * Shortest paths are calculated per OD pair; pedestrians remain individual agents,
 * queue at signalized crossing edges, and continue walking after leaving a green.
 */
object NetworkPedestrianSimulationEngine {
    private data class Arc(val edge: PedestrianNetworkEdge, val from: String, val to: String)
    private data class Agent(
        val id: Long,
        val demandId: String,
        val route: List<Arc>,
        val speed: Double,
        val arrivalTime: Double,
        var edgeIndex: Int = 0,
        var position: Double = 0.0,
        var waiting: Boolean = true,
        var waitingSeconds: Double = 0.0
    )
    private data class DemandState(
        val demand: PedestrianOdDemand,
        val route: List<Arc>?,
        var nextArrival: Double,
        var generated: Int = 0,
        var completed: Int = 0,
        var waitingAtEnd: Int = 0,
        var travelTimeSum: Double = 0.0,
        var waitTimeSum: Double = 0.0
    )

    fun run(
        network: RoadNetwork,
        durationSeconds: Int = 900,
        timeStepSeconds: Double = 0.25,
        signalOffsetsSeconds: Map<String, Int> = emptyMap()
    ): NetworkPedestrianSimulationResult {
        require(durationSeconds in 60..7200)
        require(timeStepSeconds.isFinite() && timeStepSeconds in 0.05..1.0)
        require(network.pedestrianNodes.map { it.id }.distinct().size == network.pedestrianNodes.size)
        require(network.pedestrianEdges.map { it.id }.distinct().size == network.pedestrianEdges.size)
        require(network.pedestrianDemands.map { it.id }.distinct().size == network.pedestrianDemands.size)

        val diagnostics = mutableListOf<String>()
        val nodes = network.pedestrianNodes.associateBy { it.id }
        val intersections = network.intersections.associateBy { it.id }
        val edges = network.pedestrianEdges
        val validEdges = edges.filter { edge ->
            val nodesValid = edge.fromNodeId in nodes && edge.toNodeId in nodes
            if (!nodesValid) diagnostics += "Пешеходный участок «${edge.id}» отключён: отсутствует один из узлов."
            val crossingValid = if (edge.crossingId == null) true else {
                val intersection = intersections[edge.crossingIntersectionId]
                val valid = intersection != null && intersection.pedestrianCrossings.any { it.id == edge.crossingId }
                if (!valid) diagnostics += "Пешеходный участок «${edge.id}» отключён: связанный переход или перекрёсток удалён."
                valid
            }
            nodesValid && crossingValid
        }
        val adjacency = mutableMapOf<String, MutableList<Arc>>()
        validEdges.forEach { edge ->
            adjacency.getOrPut(edge.fromNodeId) { mutableListOf() } += Arc(edge, edge.fromNodeId, edge.toNodeId)
            if (edge.bidirectional) {
                adjacency.getOrPut(edge.toNodeId) { mutableListOf() } += Arc(edge, edge.toNodeId, edge.fromNodeId)
            }
        }

        fun shortestPath(origin: String, destination: String): List<Arc>? {
            if (origin !in nodes || destination !in nodes) return null
            val distance = mutableMapOf(origin to 0.0)
            val previous = mutableMapOf<String, Pair<String, Arc>>()
            val unsettled = nodes.keys.toMutableSet()
            while (unsettled.isNotEmpty()) {
                val current = unsettled.minByOrNull { distance[it] ?: Double.POSITIVE_INFINITY } ?: break
                val currentDistance = distance[current] ?: Double.POSITIVE_INFINITY
                if (!currentDistance.isFinite()) break
                unsettled.remove(current)
                if (current == destination) break
                adjacency[current].orEmpty().forEach { arc ->
                    if (arc.to !in unsettled) return@forEach
                    val candidate = currentDistance + arc.edge.lengthMeters
                    if (candidate < (distance[arc.to] ?: Double.POSITIVE_INFINITY)) {
                        distance[arc.to] = candidate
                        previous[arc.to] = current to arc
                    }
                }
            }
            if (destination !in previous) return if (origin == destination) emptyList() else null
            val route = mutableListOf<Arc>()
            var cursor = destination
            while (cursor != origin) {
                val step = previous[cursor] ?: return null
                route += step.second
                cursor = step.first
            }
            return route.asReversed()
        }

        val demandStates = network.pedestrianDemands.map { demand ->
            require(demand.originNodeId in nodes && demand.destinationNodeId in nodes) {
                "Пешеходный спрос «${demand.id}» ссылается на отсутствующий узел."
            }
            val route = shortestPath(demand.originNodeId, demand.destinationNodeId)
            if (route == null) diagnostics += "Для пешеходного потока «${demand.id}» не найден связный маршрут."
            else if (route.isEmpty()) diagnostics += "Начало и конец пешеходного маршрута «${demand.id}» совпадают."
            DemandState(demand, route, if (demand.pedestriansPerHour > 0.0) 3600.0 / demand.pedestriansPerHour else Double.POSITIVE_INFINITY)
        }
        val timingReports = intersections.mapValues { (_, intersection) -> SignalPlanTimingAnalyzer.analyze(intersection) }
        val validCrossingWindows = mutableMapOf<Pair<String, String>, List<SignalPhaseWindow>>()
        validEdges.filter { it.crossingId != null }.forEach { edge ->
            val intersectionId = edge.crossingIntersectionId!!
            val crossingId = edge.crossingId!!
            val intersection = intersections.getValue(intersectionId)
            val report = timingReports.getValue(intersectionId)
            val plan = intersection.signalPlan
            val assignedPhases = plan?.phases.orEmpty().filter { crossingId in it.greenCrosswalkIds }.map { it.id }.toSet()
            val unsafePhases = report.diagnostics.filter {
                it.code == SignalPlanIssueCode.PEDESTRIAN_VEHICLE_CONFLICT ||
                    it.code == SignalPlanIssueCode.CROSSWALK_ASSIGNED_MULTIPLE_PHASES
            }.mapNotNull { it.phaseId }.toSet()
            val windows = if (plan?.enabled == true && report.isValid) report.phaseWindows.filter {
                it.phaseId in assignedPhases && it.phaseId !in unsafePhases
            } else emptyList()
            validCrossingWindows[intersectionId to crossingId] = windows
            if (windows.isEmpty()) diagnostics += "Переход «${intersection.pedestrianCrossings.first { it.id == crossingId }.name}» на узле «${intersection.name}» не имеет безопасного разрешающего интервала; поток будет ожидать."
        }

        val agents = mutableListOf<Agent>()
        val lastEntryByEdge = mutableMapOf<String, Double>()
        var nextId = 1L
        var time = 0.0
        var nextSnapshot = 0.0
        var maximumQueue = 0
        var totalCompleted = 0
        val snapshots = mutableListOf<NetworkPedestrianSnapshot>()
        val step = timeStepSeconds

        fun canEnterCrossing(edge: PedestrianNetworkEdge, at: Double, speed: Double): Boolean {
            val intersectionId = edge.crossingIntersectionId ?: return true
            val crossingId = edge.crossingId ?: return true
            val intersection = intersections[intersectionId] ?: return false
            val report = timingReports[intersectionId] ?: return false
            if (report.cycleLengthSeconds <= 0) return false
            val offset = signalOffsetsSeconds[intersectionId] ?: 0
            val cyclePosition = ((at + offset) % report.cycleLengthSeconds + report.cycleLengthSeconds) % report.cycleLengthSeconds
            val remaining = validCrossingWindows[intersectionId to crossingId].orEmpty().firstOrNull {
                cyclePosition >= it.startSeconds && cyclePosition < it.greenEndSeconds
            }?.let { it.greenEndSeconds - cyclePosition } ?: return false
            return remaining + 1e-9 >= edge.lengthMeters / speed + 1.0 &&
                intersection.signalPlan?.enabled == true
        }

        while (time <= durationSeconds + 1e-9) {
            demandStates.forEach { state ->
                val route = state.route
                if (route == null || route.isEmpty()) return@forEach
                val interval = if (state.demand.pedestriansPerHour > 0.0) 3600.0 / state.demand.pedestriansPerHour else Double.POSITIVE_INFINITY
                while (state.nextArrival <= time + 1e-9) {
                    val pedestrianId = nextId++
                    val speedVariation = 0.85 + (pedestrianId % 7L).toDouble() * 0.05
                    val individualSpeed = (state.demand.walkingSpeedMetersPerSecond * speedVariation).coerceIn(0.5, 2.5)
                    agents += Agent(pedestrianId, state.demand.id, route, individualSpeed, state.nextArrival)
                    state.generated++
                    state.nextArrival += interval
                }
            }

            val edgeOccupancy = agents.filter { it.edgeIndex < it.route.size && !it.waiting }
                .groupingBy { it.route[it.edgeIndex].edge.id }.eachCount()
            agents.toList().forEach { agent ->
                if (agent.edgeIndex >= agent.route.size) return@forEach
                val arc = agent.route[agent.edgeIndex]
                val edge = arc.edge
                val speedLimit = min(agent.speed, edge.walkingSpeedMetersPerSecond)
                val density = (edgeOccupancy[edge.id] ?: 0).toDouble() /
                    (edge.lengthMeters * edge.widthMeters).coerceAtLeast(0.5)
                val walkingSpeed = speedLimit * (1.0 - density / 3.0).coerceIn(0.45, 1.0)
                val entryHeadway = max(0.35, 0.8 / (edge.widthMeters * 1.5 * walkingSpeed).coerceAtLeast(0.1))
                val lastEntry = lastEntryByEdge[edge.id] ?: Double.NEGATIVE_INFINITY
                val signalAllows = edge.crossingId == null || canEnterCrossing(edge, time, walkingSpeed)
                val capacityAllows = time - lastEntry >= entryHeadway
                if (agent.waiting) {
                    agent.waitingSeconds += step
                    if (signalAllows && capacityAllows) {
                        agent.waiting = false
                        lastEntryByEdge[edge.id] = time
                    }
                } else if (agent.position == 0.0 && !capacityAllows) {
                    agent.waiting = true
                    agent.waitingSeconds += step
                }
                if (!agent.waiting) {
                    agent.position += walkingSpeed * step
                    if (agent.position >= edge.lengthMeters) {
                        agent.edgeIndex++
                        agent.position = 0.0
                        agent.waiting = agent.edgeIndex < agent.route.size
                        if (agent.edgeIndex >= agent.route.size) {
                            val state = demandStates.first { it.demand.id == agent.demandId }
                            state.completed++
                            state.travelTimeSum += time + step - agent.arrivalTime
                            state.waitTimeSum += agent.waitingSeconds
                            totalCompleted++
                        }
                    }
                }
            }
            agents.removeAll { it.edgeIndex >= it.route.size }
            val waiting = agents.count { it.waiting && it.route[it.edgeIndex].edge.crossingId != null }
            maximumQueue = max(maximumQueue, waiting)
            if (time + 1e-9 >= nextSnapshot || time >= durationSeconds - 1e-9) {
                val states = agents.map { agent ->
                    val arc = agent.route[agent.edgeIndex]
                    NetworkPedestrianState(
                        id = agent.id,
                        demandId = agent.demandId,
                        edgeId = arc.edge.id,
                        fromNodeId = arc.from,
                        toNodeId = arc.to,
                        positionMeters = agent.position,
                        progress = (agent.position / arc.edge.lengthMeters).coerceIn(0.0, 1.0),
                        speedMetersPerSecond = min(agent.speed, arc.edge.walkingSpeedMetersPerSecond),
                        waiting = agent.waiting,
                        routeEdgeIds = agent.route.map { it.edge.id }
                    )
                }
                snapshots += NetworkPedestrianSnapshot(time, states.take(500), waiting, totalCompleted, states.size)
                nextSnapshot += 1.0
            }
            time += step
        }

        demandStates.forEach { state ->
            state.waitingAtEnd = agents.count { it.demandId == state.demand.id && it.waiting }
        }
        val generated = demandStates.sumOf { it.generated }
        val completed = demandStates.sumOf { it.completed }
        val totalWait = demandStates.sumOf { it.waitTimeSum } + agents.sumOf { it.waitingSeconds }
        val totalTravel = demandStates.sumOf { it.travelTimeSum }
        val metrics = demandStates.map { state ->
            PedestrianOdMetric(
                demandId = state.demand.id,
                generated = state.generated,
                completed = state.completed,
                waitingAtEnd = state.waitingAtEnd,
                averageTravelTimeSeconds = if (state.completed == 0) 0.0 else state.travelTimeSum / state.completed,
                averageWaitingSeconds = if (state.generated == 0) 0.0 else (state.waitTimeSum + agents.filter { it.demandId == state.demand.id }.sumOf { it.waitingSeconds }) / state.generated,
                unreachable = state.route == null
            )
        }
        return NetworkPedestrianSimulationResult(
            durationSeconds, generated, completed, agents.count { it.waiting }, maximumQueue,
            if (completed == 0) 0.0 else totalTravel / completed,
            if (generated == 0) 0.0 else totalWait / generated,
            snapshots, metrics, diagnostics.distinct()
        )
    }
}
