package ru.trafficsignalstudio.feature.editor

import android.graphics.Paint as AndroidPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.trafficsignalstudio.model.PedestrianNetworkEdge
import ru.trafficsignalstudio.model.PedestrianNetworkNode
import ru.trafficsignalstudio.model.PedestrianOdDemand
import ru.trafficsignalstudio.model.Point2D
import ru.trafficsignalstudio.model.RoadNetwork
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private data class PedestrianChoice(val id: String, val title: String)
private enum class PedestrianMapTool { ADD_NODE, CONNECT, SELECT }

private data class PedestrianMapTransform(
    val minX: Double, val minY: Double, val maxY: Double,
    val scale: Float, val offsetX: Float, val offsetY: Float, val height: Float
) {
    fun map(p: Point2D) = Offset(offsetX + ((p.xMeters - minX) * scale).toFloat(),
        height - offsetY - ((p.yMeters - minY) * scale).toFloat())
    fun world(p: Offset) = Point2D(minX + (p.x - offsetX) / scale, maxY - (p.y - offsetY) / scale)
}

private fun pedestrianIntersectionCenters(network: RoadNetwork): Map<String, Point2D> {
    val intersections = network.intersections
    val actual = intersections.associate { it.id to it.center }
    if (intersections.size <= 1 || actual.values.distinct().size > 1) return actual
    // Older projects can have the default (0, 0) centre for every node.
    // Arrange those intersections in a stable grid so their street geometry remains editable.
    val columns = ceil(sqrt(intersections.size.toDouble())).toInt().coerceAtLeast(1)
    return intersections.mapIndexed { index, intersection ->
        intersection.id to Point2D((index % columns) * 110.0, -(index / columns) * 95.0)
    }.toMap()
}

private fun pedestrianMapTransform(network: RoadNetwork, width: Float, height: Float): PedestrianMapTransform {
    val centers = pedestrianIntersectionCenters(network)
    val autoLayout = network.intersections.size > 1 && network.intersections.map { it.center }.distinct().size <= 1
    val points = mutableListOf<Point2D>()
    network.intersections.forEach { node ->
        val center = centers[node.id] ?: node.center
        points += center
        node.roadSegments.forEach { road -> road.centerline.forEach { p ->
            points += Point2D(center.xMeters + p.xMeters, center.yMeters + p.yMeters)
        } }
        node.approaches.forEach { approach ->
            val angle = Math.toRadians(approach.headingDegrees)
            points += Point2D(center.xMeters + kotlin.math.cos(angle) * 35.0,
                center.yMeters + kotlin.math.sin(angle) * 35.0)
        }
        node.pedestrianCrossings.forEach { crossing ->
            points += Point2D(center.xMeters + crossing.start.xMeters, center.yMeters + crossing.start.yMeters)
            points += Point2D(center.xMeters + crossing.end.xMeters, center.yMeters + crossing.end.yMeters)
        }
    }
    network.trafficLinks.forEach { link ->
        if (link.centerline.isNotEmpty() && !autoLayout) points += link.centerline
        else {
            centers[link.fromIntersectionId]?.let(points::add)
            centers[link.toIntersectionId]?.let(points::add)
        }
    }
    points += network.pedestrianNodes.map { it.point }
    if (points.isEmpty()) points += Point2D(0.0, 0.0)
    val minX = points.minOf { it.xMeters } - 12.0
    val maxX = points.maxOf { it.xMeters } + 12.0
    val minY = points.minOf { it.yMeters } - 12.0
    val maxY = points.maxOf { it.yMeters } + 12.0
    val worldWidth = (maxX - minX).coerceAtLeast(1.0)
    val worldHeight = (maxY - minY).coerceAtLeast(1.0)
    val scale = min((width - 24f).coerceAtLeast(1f) / worldWidth.toFloat(),
        (height - 24f).coerceAtLeast(1f) / worldHeight.toFloat()).coerceAtLeast(0.01f)
    return PedestrianMapTransform(minX, minY, maxY, scale,
        (width - worldWidth.toFloat() * scale) / 2f,
        (height - worldHeight.toFloat() * scale) / 2f, height)
}

@Composable
fun NetworkPedestrianEditorDialog(network: RoadNetwork, onDismiss: () -> Unit, onNetworkChange: (RoadNetwork) -> Unit) {
    var tool by remember { mutableStateOf(PedestrianMapTool.ADD_NODE) }
    var nodeName by remember { mutableStateOf("") }
    var selectedNodeId by remember { mutableStateOf<String?>(null) }
    var pendingFromId by remember { mutableStateOf<String?>(null) }
    var edgeWidth by remember { mutableStateOf("2.0") }
    var edgeSpeed by remember { mutableStateOf("1.2") }
    var bidirectional by remember { mutableStateOf(true) }
    var crossingKey by remember { mutableStateOf("") }
    var flow by remember { mutableStateOf("300") }
    var demandSpeed by remember { mutableStateOf("1.2") }
    var origin by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.firstOrNull()?.id.orEmpty()) }
    var destination by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.getOrNull(1)?.id.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val crossingOptions = network.intersections.flatMap { intersection ->
        intersection.pedestrianCrossings.map { PedestrianChoice(intersection.id + "|" + it.id, intersection.name + " · " + it.name) }
    }
    val selectedNode = network.pedestrianNodes.firstOrNull { it.id == selectedNodeId }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(8.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Пешеходная инфраструктура", style = MaterialTheme.typography.titleLarge)
                        Text("Узлы: ${network.pedestrianNodes.size} · участки: ${network.pedestrianEdges.size} · потоки: ${network.pedestrianDemands.size}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = onDismiss) { Text("Готово") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(PedestrianMapTool.ADD_NODE to "Узел", PedestrianMapTool.CONNECT to "Участок",
                        PedestrianMapTool.SELECT to "Выбор").forEach { (candidate, label) ->
                        if (tool == candidate) Button(onClick = { tool = candidate; pendingFromId = null }, modifier = Modifier.weight(1f)) {
                            Text(label)
                        } else OutlinedButton(onClick = { tool = candidate; pendingFromId = null }, modifier = Modifier.weight(1f)) {
                            Text(label)
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().height(330.dp).background(Color(0xFF263238))) {
                    Canvas(Modifier.fillMaxSize().pointerInput(network, tool, edgeWidth, edgeSpeed, bidirectional, crossingKey) {
                        detectTapGestures { tap ->
                            val transform = pedestrianMapTransform(network, size.width.toFloat(), size.height.toFloat())
                            val nearest = network.pedestrianNodes.map { node ->
                                node to transform.map(node.point)
                            }.minByOrNull { (_, p) -> hypot((p.x - tap.x).toDouble(), (p.y - tap.y).toDouble()) }
                                ?.takeIf { (_, p) -> hypot((p.x - tap.x).toDouble(), (p.y - tap.y).toDouble()) < 22.0 }?.first
                            when (tool) {
                                PedestrianMapTool.ADD_NODE -> {
                                    if (nearest != null) {
                                        selectedNodeId = nearest.id
                                        error = "Нажмите на свободное место карты, не на существующий узел."
                                    } else {
                                        val name = nodeName.trim().ifBlank { "Узел ${network.pedestrianNodes.size + 1}" }
                                        val created = PedestrianNetworkNode(name = name, point = transform.world(tap))
                                        onNetworkChange(network.copy(pedestrianNodes = network.pedestrianNodes + created))
                                        selectedNodeId = created.id
                                        nodeName = ""
                                        error = null
                                    }
                                }
                                PedestrianMapTool.CONNECT -> {
                                    if (nearest == null) error = "Выберите существующий узел на карте."
                                    else if (pendingFromId == null) {
                                        pendingFromId = nearest.id
                                        selectedNodeId = nearest.id
                                        error = "Теперь выберите второй узел."
                                    } else if (pendingFromId == nearest.id) {
                                        pendingFromId = null
                                        error = "Начальный и конечный узлы должны отличаться."
                                    } else {
                                        val from = network.pedestrianNodes.firstOrNull { it.id == pendingFromId }
                                        val ids = crossingKey.split('|')
                                        val crossing = if (ids.size == 2) network.intersections.firstOrNull { it.id == ids[0] }
                                            ?.pedestrianCrossings?.firstOrNull { it.id == ids[1] } else null
                                        val width = edgeWidth.replace(',', '.').toDoubleOrNull()
                                        val speed = edgeSpeed.replace(',', '.').toDoubleOrNull()
                                        val length = from?.let { hypot(nearest.point.xMeters - it.point.xMeters,
                                            nearest.point.yMeters - it.point.yMeters) } ?: 0.0
                                        if (from != null && length >= 0.5 && width != null && width in 0.5..20.0 &&
                                            speed != null && speed in 0.5..2.5 && (crossingKey.isBlank() || crossing != null)) {
                                            val edge = PedestrianNetworkEdge(fromNodeId = from.id, toNodeId = nearest.id,
                                                lengthMeters = crossing?.crossingLengthMeters ?: length,
                                                widthMeters = crossing?.widthMeters ?: width,
                                                walkingSpeedMetersPerSecond = speed, bidirectional = bidirectional,
                                                crossingIntersectionId = if (crossing != null) ids[0] else null,
                                                crossingId = crossing?.id)
                                            onNetworkChange(network.copy(pedestrianEdges = network.pedestrianEdges + edge))
                                            selectedNodeId = nearest.id
                                            pendingFromId = null
                                            error = null
                                        } else {
                                            pendingFromId = null
                                            error = "Проверьте ширину, скорость и привязку перехода."
                                        }
                                    }
                                }
                                PedestrianMapTool.SELECT -> {
                                    selectedNodeId = nearest?.id
                                    pendingFromId = null
                                }
                            }
                        }
                    }) {
                        val transform = pedestrianMapTransform(network, size.width, size.height)
                        fun path(points: List<Point2D>): Path = Path().apply {
                            points.forEachIndexed { i, p ->
                                val q = transform.map(p)
                                if (i == 0) moveTo(q.x, q.y) else lineTo(q.x, q.y)
                            }
                        }
                        val intersectionCenters = pedestrianIntersectionCenters(network)
                        val autoLayout = network.intersections.size > 1 && network.intersections.map { it.center }.distinct().size <= 1
                        network.trafficLinks.filter { it.enabled }.forEach { link ->
                            val pts = if (link.centerline.isNotEmpty() && !autoLayout) link.centerline else listOf(
                                intersectionCenters[link.fromIntersectionId] ?: Point2D(0.0, 0.0),
                                intersectionCenters[link.toIntersectionId] ?: Point2D(0.0, 0.0))
                            drawPath(path(pts), Color(0xFF546E7A),
                                style = Stroke((link.laneCount * link.laneWidthMeters * transform.scale).toFloat().coerceAtLeast(5f)))
                        }
                        network.intersections.forEach { intersection ->
                            val mapCenter = intersectionCenters[intersection.id] ?: intersection.center
                            intersection.roadSegments.forEach { road ->
                                val pts = road.centerline.map { Point2D(mapCenter.xMeters + it.xMeters,
                                    mapCenter.yMeters + it.yMeters) }
                                drawPath(path(pts), Color(0xFF455A64),
                                    style = Stroke((road.widthMeters * transform.scale).toFloat().coerceAtLeast(5f)))
                                drawPath(path(pts), Color(0xFFB0BEC5), style = Stroke(1f))
                            }
                            intersection.approaches.forEach { approach ->
                                val a = Math.toRadians(approach.headingDegrees)
                                val end = Point2D(mapCenter.xMeters + kotlin.math.cos(a) * 35.0,
                                    mapCenter.yMeters + kotlin.math.sin(a) * 35.0)
                                drawPath(path(listOf(mapCenter, end)), Color(0xFF455A64),
                                    style = Stroke((max(1, approach.lanes.size) * 3.5f * transform.scale).coerceAtLeast(5f)))
                            }
                            intersection.pedestrianCrossings.forEach { crossing ->
                                drawPath(path(listOf(
                                    Point2D(mapCenter.xMeters + crossing.start.xMeters, mapCenter.yMeters + crossing.start.yMeters),
                                    Point2D(mapCenter.xMeters + crossing.end.xMeters, mapCenter.yMeters + crossing.end.yMeters)
                                )), Color(0xFF80CBC4), style = Stroke(5f))
                            }
                            val p = transform.map(mapCenter)
                            drawCircle(Color(0xFF90A4AE), 5f, p)
                            drawContext.canvas.nativeCanvas.drawText(intersection.name.take(16), p.x + 7f, p.y - 7f,
                                AndroidPaint().apply { color = android.graphics.Color.WHITE; textSize = 10f; isFakeBoldText = true })
                        }
                        network.pedestrianEdges.forEach { edge ->
                            val a = network.pedestrianNodes.firstOrNull { it.id == edge.fromNodeId } ?: return@forEach
                            val b = network.pedestrianNodes.firstOrNull { it.id == edge.toNodeId } ?: return@forEach
                            drawLine(if (edge.crossingId == null) Color(0xFF4FC3F7) else Color(0xFFFFC107),
                                transform.map(a.point), transform.map(b.point), if (edge.crossingId == null) 3.5f else 6f)
                        }
                        network.pedestrianNodes.forEach { node ->
                            val p = transform.map(node.point)
                            val color = if (node.id == pendingFromId) Color(0xFFFFC107)
                                else if (node.id == selectedNodeId) Color(0xFF69F0AE) else Color(0xFF29B6F6)
                            drawCircle(color, if (node.id == selectedNodeId) 8f else 6f, p)
                            drawCircle(Color.White, 9f, p, style = Stroke(1f))
                            drawContext.canvas.nativeCanvas.drawText(node.name.take(12), p.x + 8f, p.y - 8f,
                                AndroidPaint().apply { this.color = android.graphics.Color.WHITE; textSize = 10f })
                        }
                    }
                    Text(when (tool) {
                        PedestrianMapTool.ADD_NODE -> "Коснитесь свободного места, чтобы поставить узел"
                        PedestrianMapTool.CONNECT -> if (pendingFromId == null) "Выберите начало участка" else "Выберите конец участка"
                        PedestrianMapTool.SELECT -> "Выберите узел на схеме"
                    }, Modifier.align(Alignment.BottomStart).padding(7.dp), color = Color.White,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (tool == PedestrianMapTool.ADD_NODE) {
                    OutlinedTextField(nodeName, { nodeName = it }, label = { Text("Название узла (необязательно)") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                if (tool == PedestrianMapTool.CONNECT) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(edgeWidth, { edgeWidth = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                            label = { Text("Ширина, м") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(edgeSpeed, { edgeSpeed = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                            label = { Text("Скорость, м/с") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Двустороннее движение")
                        Switch(checked = bidirectional, onCheckedChange = { bidirectional = it })
                    }
                    PedestrianDropdown("Связать с переходом", listOf(PedestrianChoice("", "Обычный тротуар")) + crossingOptions,
                        crossingKey, onSelect = { crossingKey = it })
                }
                selectedNode?.let { node ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Выбран: ${node.name} · (%.1f; %.1f) м".format(node.point.xMeters, node.point.yMeters),
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            onNetworkChange(network.copy(
                                pedestrianNodes = network.pedestrianNodes.filterNot { it.id == node.id },
                                pedestrianEdges = network.pedestrianEdges.filterNot { it.fromNodeId == node.id || it.toNodeId == node.id },
                                pedestrianDemands = network.pedestrianDemands.filterNot { it.originNodeId == node.id || it.destinationNodeId == node.id }))
                            selectedNodeId = null
                            pendingFromId = null
                        }) { Text("Удалить") }
                    }
                }
                Text("Пешеходные потоки", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PedestrianDropdown("Откуда", network.pedestrianNodes.map { PedestrianChoice(it.id, it.name) }, origin,
                        { origin = it }, Modifier.weight(1f))
                    PedestrianDropdown("Куда", network.pedestrianNodes.filter { it.id != origin }.map { PedestrianChoice(it.id, it.name) },
                        destination, { destination = it }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(flow, { flow = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                        label = { Text("Чел./ч") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(demandSpeed, { demandSpeed = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                        label = { Text("Скорость, м/с") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedButton(onClick = {
                    val amount = flow.replace(',', '.').toDoubleOrNull()
                    val speed = demandSpeed.replace(',', '.').toDoubleOrNull()
                    if (origin.isNotBlank() && destination.isNotBlank() && origin != destination &&
                        amount != null && amount in 0.0..20000.0 && speed != null && speed in 0.5..2.5 &&
                        network.pedestrianEdges.isNotEmpty()) {
                        onNetworkChange(network.copy(pedestrianDemands = network.pedestrianDemands +
                            PedestrianOdDemand(originNodeId = origin, destinationNodeId = destination,
                                pedestriansPerHour = amount, walkingSpeedMetersPerSecond = speed)))
                        error = null
                    } else error = "Выберите разные узлы и задайте корректную интенсивность."
                }, enabled = network.pedestrianNodes.size >= 2, modifier = Modifier.fillMaxWidth()) { Text("Добавить OD-поток") }
                network.pedestrianEdges.forEach { edge ->
                    val from = network.pedestrianNodes.firstOrNull { it.id == edge.fromNodeId }?.name ?: "?"
                    val to = network.pedestrianNodes.firstOrNull { it.id == edge.toNodeId }?.name ?: "?"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$from ${if (edge.bidirectional) "↔" else "→"} $to · ${edge.lengthMeters.toInt()} м",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { onNetworkChange(network.copy(pedestrianEdges = network.pedestrianEdges.filterNot { it.id == edge.id })) }) {
                            Text("Удалить")
                        }
                    }
                }
                network.pedestrianDemands.forEach { demand ->
                    val from = network.pedestrianNodes.firstOrNull { it.id == demand.originNodeId }?.name ?: "?"
                    val to = network.pedestrianNodes.firstOrNull { it.id == demand.destinationNodeId }?.name ?: "?"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$from → $to · ${demand.pedestriansPerHour.toInt()} чел./ч",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { onNetworkChange(network.copy(pedestrianDemands = network.pedestrianDemands.filterNot { it.id == demand.id })) }) {
                            Text("Удалить")
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun PedestrianDropdown(
    label: String, options: List<PedestrianChoice>, selectedId: String,
    onSelect: (String) -> Unit, modifier: Modifier = Modifier
) {
    var expanded by remember(label, options, selectedId) { mutableStateOf(false) }
    val selected = options.firstOrNull { it.id == selectedId }?.title ?: "Не выбрано"
    Box(modifier) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), enabled = options.isNotEmpty()) {
            Column(Modifier.fillMaxWidth()) {
                Text(label, style = MaterialTheme.typography.labelSmall)
                Text(selected, maxLines = 1)
            }
        }
        androidx.compose.material3.DropdownMenu(expanded, { expanded = false }) {
            options.forEach { option ->
                androidx.compose.material3.DropdownMenuItem(text = { Text(option.title) }, onClick = {
                    expanded = false
                    onSelect(option.id)
                })
            }
        }
    }
}
