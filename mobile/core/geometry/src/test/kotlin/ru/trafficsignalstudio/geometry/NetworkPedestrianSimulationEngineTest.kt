package ru.trafficsignalstudio.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.trafficsignalstudio.model.Intersection
import ru.trafficsignalstudio.model.IntersectionType
import ru.trafficsignalstudio.model.PedestrianCrossing
import ru.trafficsignalstudio.model.PedestrianNetworkEdge
import ru.trafficsignalstudio.model.PedestrianNetworkNode
import ru.trafficsignalstudio.model.PedestrianOdDemand
import ru.trafficsignalstudio.model.Point2D
import ru.trafficsignalstudio.model.RoadNetwork
import ru.trafficsignalstudio.model.SignalPhase
import ru.trafficsignalstudio.model.SignalPlan

class NetworkPedestrianSimulationEngineTest {
    private fun fixture(withSignal: Boolean = true): RoadNetwork {
        val crossing = PedestrianCrossing(
            id = "cross-1", name = "Переход между кварталами",
            start = Point2D(0.0, -5.0), end = Point2D(0.0, 5.0), widthMeters = 4.0
        )
        val intersection = Intersection(
            id = "junction-1", name = "Перекрёсток 1", type = IntersectionType.CUSTOM,
            approaches = emptyList(), pedestrianCrossings = listOf(crossing),
            signalPlan = if (withSignal) SignalPlan(phases = listOf(
                SignalPhase(
                    id = "ped-phase", name = "Пешеходная фаза",
                    greenConnectionIds = emptySet(), greenSeconds = 18,
                    redYellowSeconds = 0, flashingGreenSeconds = 0,
                    yellowSeconds = 3, allRedSeconds = 1,
                    greenCrosswalkIds = setOf(crossing.id)
                )
            )) else null
        )
        val nodes = listOf(
            PedestrianNetworkNode("a", "Вход в квартал", Point2D(-20.0, 0.0)),
            PedestrianNetworkNode("b", "Подход к переходу", Point2D(-5.0, 0.0)),
            PedestrianNetworkNode("c", "Выход с перехода", Point2D(5.0, 0.0)),
            PedestrianNetworkNode("d", "Остановка", Point2D(25.0, 0.0))
        )
        val edges = listOf(
            PedestrianNetworkEdge("sidewalk-a", "a", "b", 15.0, widthMeters = 2.5),
            PedestrianNetworkEdge(
                "crossing-edge", "b", "c", 10.0, widthMeters = 4.0,
                crossingIntersectionId = "junction-1", crossingId = "cross-1"
            ),
            PedestrianNetworkEdge("sidewalk-b", "c", "d", 20.0, widthMeters = 2.0)
        )
        return RoadNetwork(
            intersections = listOf(intersection),
            pedestrianNodes = nodes,
            pedestrianEdges = edges,
            pedestrianDemands = listOf(PedestrianOdDemand("commuters", "a", "d", 360.0, 1.2))
        )
    }

    @Test
    fun pedestriansRouteAcrossMultipleEdgesAndCompleteOdTrips() {
        val result = NetworkPedestrianSimulationEngine.run(fixture(), durationSeconds = 180)
        assertTrue(result.totalGenerated > 0)
        assertTrue(result.totalCompleted > 0)
        assertTrue(result.snapshots.any { snapshot ->
            snapshot.pedestrians.any { it.routeEdgeIds == listOf("sidewalk-a", "crossing-edge", "sidewalk-b") }
        })
        assertEquals(false, result.demandMetrics.single().unreachable)
        val individualSpeeds = result.snapshots.flatMap { it.pedestrians }
            .map { it.speedMetersPerSecond }.distinct()
        assertTrue("У отдельных пешеходов должны различаться скорости.", individualSpeeds.size > 1)
    }

    @Test
    fun pedestriansWaitAtUnassignedOrUnsignalizedCrossing() {
        val result = NetworkPedestrianSimulationEngine.run(fixture(withSignal = false), durationSeconds = 120)
        assertTrue(result.totalGenerated > 0)
        assertEquals(0, result.totalCompleted)
        assertTrue(result.totalWaitingAtEnd > 0)
        assertTrue(result.diagnostics.any { it.contains("не имеет безопасного") })
    }

    @Test
    fun disconnectedOriginDestinationIsReportedInsteadOfTeleportingPedestrians() {
        val network = fixture().copy(
            pedestrianDemands = listOf(PedestrianOdDemand("unreachable", "a", "d-island", 120.0)),
            pedestrianNodes = fixture().pedestrianNodes + PedestrianNetworkNode("d-island", "Изолированный узел", Point2D(100.0, 100.0))
        )
        val result = NetworkPedestrianSimulationEngine.run(network, durationSeconds = 60)
        assertEquals(0, result.totalGenerated)
        assertTrue(result.demandMetrics.single().unreachable)
        assertTrue(result.diagnostics.any { it.contains("не найден связный маршрут") })
    }

    @Test
    fun staleCrossingReferenceIsSkippedWithDiagnostic() {
        val network = fixture().copy(intersections = emptyList())
        val result = NetworkPedestrianSimulationEngine.run(network, durationSeconds = 60)
        assertEquals(0, result.totalGenerated)
        assertTrue(result.diagnostics.any { it.contains("переход или перекрёсток удалён") })
    }

    @Test
    fun oneWayEdgesAreRespectedByRouteFinder() {
        val network = fixture().copy(
            pedestrianEdges = fixture().pedestrianEdges.map {
                if (it.id == "sidewalk-b") it.copy(bidirectional = false) else it
            },
            pedestrianDemands = listOf(PedestrianOdDemand("reverse", "d", "a", 120.0))
        )
        val result = NetworkPedestrianSimulationEngine.run(network, durationSeconds = 60)
        assertTrue(result.demandMetrics.single().unreachable)
    }
}
