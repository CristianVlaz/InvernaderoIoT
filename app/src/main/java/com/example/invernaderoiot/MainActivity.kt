{
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(onClick = alVolver) { Text("Volver") }
            Spacer(modifier = Modifier.width(12.dp))
            Text("Historial en tiempo real", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "1. Historial de temperatura (°C)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFF1E88E5)
                )
                Text(
                    text = "Verde: Normal (menor a 32°C) | Rojo: Crítico (32°C o más)",
                    fontSize = 11.sp,
                    color = Color.Gray
                )
                Spacer(modifier = Modifier.height(12.dp))

                Box(modifier = Modifier.fillMaxWidth().height(170.dp).padding(horizontal = 12.dp, vertical = 16.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val minEscala = 10f
                        val maxEscala = 45f
                        val anchoPaso = if (listaHistorial.size > 1) size.width / (listaHistorial.size - 1) else 0f
                        val ruta = Path()

                        val paintTexto = Paint().apply {
                            color = android.graphics.Color.BLACK
                            textSize = 28f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = ((reg.temperatura - minEscala) / (maxEscala - minEscala)).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)
                            if (index == 0) ruta.moveTo(x, y) else ruta.lineTo(x, y)
                        }
                        if (listaHistorial.size > 1) {
                            drawPath(path = ruta, color = Color(0xFF1E88E5), style = Stroke(width = 5f))
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = ((reg.temperatura - minEscala) / (maxEscala - minEscala)).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            val colorPunto = if (reg.temperatura >= 32f) Color.Red else Color(0xFF4CAF50)
                            drawCircle(color = colorPunto, radius = 10f, center = Offset(x, y))
                            drawContext.canvas.nativeCanvas.drawText("${reg.temperatura}°", x, y - 16f, paintTexto)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "2. Historial de humedad (%)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFF0288D1)
                )
                Text(
                    text = "Azul: Normal (mayor a 35%) | Naranja: Sequía (35% o menos)",
                    fontSize = 11.sp,
                    color = Color.Gray
                )
                Spacer(modifier = Modifier.height(12.dp))

                Box(modifier = Modifier.fillMaxWidth().height(170.dp).padding(horizontal = 12.dp, vertical = 16.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val anchoPaso = if (listaHistorial.size > 1) size.width / (listaHistorial.size - 1) else 0f
                        val rutaHum = Path()

                        val paintTexto = Paint().apply {
                            color = android.graphics.Color.BLACK
                            textSize = 28f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = (reg.humedad / 100f).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)
                            if (index == 0) rutaHum.moveTo(x, y) else rutaHum.lineTo(x, y)
                        }
                        if (listaHistorial.size > 1) {
                            drawPath(path = rutaHum, color = Color(0xFF0288D1), style = Stroke(width = 5f))
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = (reg.humedad / 100f).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            val colorPunto = if (reg.humedad <= 35f) Color(0xFFE65100) else Color(0xFF0288D1)
                            drawCircle(color = colorPunto, radius = 10f, center = Offset(x, y))
                            drawContext.canvas.nativeCanvas.drawText("${reg.humedad.toInt()}%", x, y - 16f, paintTexto)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Lecturas recientes", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(8.dp))
                listaHistorial.reversed().forEach { reg ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Hora: ${reg.hora}", fontSize = 12.sp, color = Color.DarkGray)
                        Text(
                            text = "Temp: ${reg.temperatura}°C",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (reg.temperatura >= 32f) Color.Red else Color(0xFF1E88E5)
                        )
                        Text(
                            text = "Humedad: ${reg.humedad.toInt()}%",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (reg.humedad <= 35f) Color(0xFFE65100) else Color(0xFF2E7D32)
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
