package ru.trafficsignalstudio.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.trafficsignalstudio.model.PedestrianNetworkEdge
import ru.trafficsignalstudio.model.PedestrianNetworkNode
import ru.trafficsignalstudio.model.PedestrianOdDemand
import ru.trafficsignalstudio.model.Point2D
import ru.trafficsignalstudio.model.RoadNetwork

private data class PedestrianChoice(val id: String, val title: String)

@Composable
fun NetworkPedestrianEditorDialog(
    network: RoadNetwork,
    onDismiss: () -> Unit,
    onNetworkChange: (RoadNetwork) -> Unit
) {
    var nodeName by remember { mutableStateOf("") }
    var nodeX by remember { mutableStateOf("0") }
    var nodeY by remember { mutableStateOf("0") }
    var fromNode by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.firstOrNull()?.id.orEmpty()) }
    var toNode by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.getOrNull(1)?.id.orEmpty()) }
    var edgeLength by remember { mutableStateOf("25") }
    var edgeWidth by remember { mutableStateOf("2.0") }
    var edgeSpeed by remember { mutableStateOf("1.2") }
    var bidirectional by remember { mutableStateOf(true) }
    var crossingKey by remember { mutableStateOf("") }
    var origin by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.firstOrNull()?.id.orEmpty()) }
    var destination by remember(network.pedestrianNodes) { mutableStateOf(network.pedestrianNodes.getOrNull(1)?.id.orEmpty()) }
    var flow by remember { mutableStateOf("300") }
    var demandSpeed by remember { mutableStateOf("1.2") }
    var error by remember { mutableStateOf<String?>(null) }
    val crossingOptions = network.intersections.flatMap { intersection ->
        intersection.pedestrianCrossings.map { crossing ->
            PedestrianChoice(intersection.id + "|" + crossing.id, intersection.name + " · " + crossing.name)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Пешеходный уличный граф") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("1. Узлы графа", style = MaterialTheme.typography.titleSmall)
                Text("Создавайте узлы на тротуарах, у входов, остановок, площадей и концов переходов. Координаты задаются в метрах в общей системе сети.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(nodeName, { nodeName = it }, label = { Text("Название узла") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(nodeX, { nodeX = it.filter { ch -> ch.isDigit() || ch == '-' || ch == '.' || ch == ',' } },
                        label = { Text("X, м") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(nodeY, { nodeY = it.filter { ch -> ch.isDigit() || ch == '-' || ch == '.' || ch == ',' } },
                        label = { Text("Y, м") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedButton(onClick = {
                    val x = nodeX.replace(',', '.').toDoubleOrNull()
                    val y = nodeY.replace(',', '.').toDoubleOrNull()
                    if (nodeName.isNotBlank() && x != null && y != null && x.isFinite() && y.isFinite()) {
                        val node = PedestrianNetworkNode(name = nodeName.trim(), point = Point2D(x, y))
                        onNetworkChange(network.copy(pedestrianNodes = network.pedestrianNodes + node))
                        nodeName = ""
                        error = null
                    } else error = "Укажите название и корректные координаты узла."
                }, modifier = Modifier.fillMaxWidth()) { Text("Добавить узел") }
                network.pedestrianNodes.forEach { node ->
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("${node.name} · (%.1f; %.1f)".format(node.point.xMeters, node.point.yMeters),
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            onNetworkChange(network.copy(
                                pedestrianNodes = network.pedestrianNodes.filterNot { it.id == node.id },
                                pedestrianEdges = network.pedestrianEdges.filterNot { it.fromNodeId == node.id || it.toNodeId == node.id },
                                pedestrianDemands = network.pedestrianDemands.filterNot { it.originNodeId == node.id || it.destinationNodeId == node.id }
                            ))
                        }) { Text("Удалить") }
                    }
                }

                Text("2. Участки тротуаров и переходов", style = MaterialTheme.typography.titleSmall)
                PedestrianDropdown("От узла", network.pedestrianNodes.map { PedestrianChoice(it.id, it.name) }, fromNode) { fromNode = it }
                PedestrianDropdown("К узлу", network.pedestrianNodes.filter { it.id != fromNode }.map { PedestrianChoice(it.id, it.name) }, toNode) { toNode = it }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(edgeLength, { edgeLength = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                        label = { Text("Длина, м") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(edgeWidth, { edgeWidth = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                        label = { Text("Ширина, м") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedTextField(edgeSpeed, { edgeSpeed = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                    label = { Text("Ограничение скорости ходьбы, м/с") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Двустороннее движение")
                    Switch(checked = bidirectional, onCheckedChange = { bidirectional = it })
                }
                PedestrianDropdown("Тип участка / регулируемый переход", listOf(PedestrianChoice("", "Тротуар / дорожка")) + crossingOptions,
                    crossingKey) {
                    crossingKey = it
                    val ids = it.split('|')
                    if (ids.size == 2) {
                        val crossing = network.intersections.firstOrNull { node -> node.id == ids[0] }
                            ?.pedestrianCrossings?.firstOrNull { crosswalk -> crosswalk.id == ids[1] }
                        if (crossing != null) {
                            edgeLength = "%.1f".format(java.util.Locale.US, crossing.crossingLengthMeters)
                            edgeWidth = "%.1f".format(java.util.Locale.US, crossing.widthMeters)
                        }
                    }
                }
                OutlinedButton(onClick = {
                    val length = edgeLength.replace(',', '.').toDoubleOrNull()
                    val width = edgeWidth.replace(',', '.').toDoubleOrNull()
                    val speed = edgeSpeed.replace(',', '.').toDoubleOrNull()
                    val crossing = crossingKey.split('|')
                    val isCrossing = crossingKey.isNotBlank() && crossing.size == 2
                    if (fromNode.isNotBlank() && toNode.isNotBlank() && fromNode != toNode &&
                        length != null && length in 0.5..100000.0 && width != null && width in 0.5..20.0 &&
                        speed != null && speed in 0.5..2.5 && network.pedestrianNodes.any { it.id == fromNode } && network.pedestrianNodes.any { it.id == toNode }) {
                        val edge = PedestrianNetworkEdge(
                            fromNodeId = fromNode, toNodeId = toNode, lengthMeters = length,
                            widthMeters = width, walkingSpeedMetersPerSecond = speed, bidirectional = bidirectional,
                            crossingIntersectionId = if (isCrossing) crossing[0] else null,
                            crossingId = if (isCrossing) crossing[1] else null
                        )
                        onNetworkChange(network.copy(pedestrianEdges = network.pedestrianEdges + edge))
                        error = null
                    } else error = "Выберите два разных узла и задайте корректные длину и ширину участка."
                }, enabled = network.pedestrianNodes.size >= 2, modifier = Modifier.fillMaxWidth()) {
                    Text("Добавить участок")
                }
                network.pedestrianEdges.forEach { edge ->
                    val from = network.pedestrianNodes.firstOrNull { it.id == edge.fromNodeId }?.name ?: "?"
                    val to = network.pedestrianNodes.firstOrNull { it.id == edge.toNodeId }?.name ?: "?"
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("$from ${if (edge.bidirectional) "↔" else "→"} $to · ${edge.lengthMeters.toInt()} м" +
                            if (edge.crossingId == null) " · тротуар" else " · регулируемый переход",
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            onNetworkChange(network.copy(pedestrianEdges = network.pedestrianEdges.filterNot { it.id == edge.id }))
                        }) { Text("Удалить") }
                    }
                }

                Text("3. Матрица корреспонденций", style = MaterialTheme.typography.titleSmall)
                PedestrianDropdown("Откуда", network.pedestrianNodes.map { PedestrianChoice(it.id, it.name) }, origin) { origin = it }
                PedestrianDropdown("Куда", network.pedestrianNodes.filter { it.id != origin }.map { PedestrianChoice(it.id, it.name) }, destination) { destination = it }
                OutlinedTextField(flow, { flow = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                    label = { Text("Интенсивность, чел./ч") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(demandSpeed, { demandSpeed = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                    label = { Text("Средняя скорость группы, м/с") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedButton(onClick = {
                    val value = flow.replace(',', '.').toDoubleOrNull()
                    val speed = demandSpeed.replace(',', '.').toDoubleOrNull()
                    if (origin.isNotBlank() && destination.isNotBlank() && origin != destination &&
                        value != null && value in 0.0..20000.0 && speed != null && speed in 0.5..2.5 &&
                        network.pedestrianEdges.isNotEmpty()) {
                        onNetworkChange(network.copy(pedestrianDemands = network.pedestrianDemands +
                            PedestrianOdDemand(originNodeId = origin, destinationNodeId = destination, pedestriansPerHour = value,
                                walkingSpeedMetersPerSecond = speed)))
                        error = null
                    } else error = "Для потока выберите разные узлы, интенсивность и создайте связные участки."
                }, enabled = network.pedestrianNodes.size >= 2, modifier = Modifier.fillMaxWidth()) {
                    Text("Добавить пешеходный поток")
                }
                network.pedestrianDemands.forEach { demand ->
                    val from = network.pedestrianNodes.firstOrNull { it.id == demand.originNodeId }?.name ?: "?"
                    val to = network.pedestrianNodes.firstOrNull { it.id == demand.destinationNodeId }?.name ?: "?"
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("$from → $to · ${demand.pedestriansPerHour.toInt()} чел./ч",
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            onNetworkChange(network.copy(pedestrianDemands = network.pedestrianDemands.filterNot { it.id == demand.id }))
                        }) { Text("Удалить") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } }
    )
}

@Composable
private fun PedestrianDropdown(
    label: String,
    options: List<PedestrianChoice>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    var expanded by remember(label, options, selectedId) { mutableStateOf(false) }
    val selected = options.firstOrNull { it.id == selectedId }?.title ?: "Не выбрано"
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), enabled = options.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(label, style = MaterialTheme.typography.labelSmall)
                Text(selected, maxLines = 1)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.title) }, onClick = {
                    expanded = false
                    onSelect(option.id)
                })
            }
        }
    }
}
