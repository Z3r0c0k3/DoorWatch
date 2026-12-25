package dev.frontconsole.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

@Composable
internal fun WeatherDialog(onDismiss: () -> Unit) {
    val model = weatherModel()
    val state = model.state
    val weather = state.forecast
    var query by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<WeatherCity>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val canSearch = query.trim().length >= 2 && !searching && !state.loading
    fun search() {
        if (!canSearch) return
        focus.clearFocus()
        searching = true
        failed = false
        results = null
        scope.launch {
            try {
                results = model.search(query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                searching = false
            }
        }
    }
    fun choose(city: WeatherCity) {
        model.refresh(city = city, force = true)
        query = ""
        results = null
        failed = false
        focus.clearFocus()
    }
    ConsoleDialog("오늘의 날씨", onDismiss) {
        item {
            Column(Modifier.fillMaxWidth().background(Tokens.tint, RoundedCornerShape(20.dp)).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(state.city.name, Modifier.weight(1f), color = Tokens.accent,
                        fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    if (weather != null) Text("${weather.sky.label}  ${weather.temperature}°",
                        color = Tokens.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                if (state.city.region.isNotBlank()) Text(state.city.region, fontSize = 13.sp, color = Tokens.subdued)
                Spacer(Modifier.height(10.dp))
                Text(state.summary, color = Tokens.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (weather != null) {
                    val details = listOfNotNull(weather.low?.let { "최저 ${it}°" },
                        weather.high?.let { "최고 ${it}°" }, weather.chance?.let { "강수 확률 최대 $it%" })
                    if (details.isNotEmpty()) Text(details.joinToString("  ·  "), Modifier.padding(top = 6.dp),
                        color = Tokens.subdued, fontSize = 14.sp)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val stamp = weather?.time?.format(DateTimeFormatter.ofPattern("HH:mm"))
                Text(when {
                    state.loading -> "예보를 확인하고 있어요"
                    state.offline && stamp == null -> "연결을 확인하고 다시 시도해 주세요"
                    state.offline -> "$stamp 기준 · 새로고침 실패"
                    else -> "${weather?.source?.label.orEmpty()} · $stamp 조회"
                }, Modifier.weight(1f), fontSize = 13.sp, color = Tokens.subdued)
                TextButton(enabled = !state.loading, onClick = { model.refresh(force = true) }) { Text("새로고침") }
            }
        }
        if (state.notice != null) item {
            Text(state.notice, fontSize = 14.sp, color = Tokens.danger)
        }
        item {
            Text("날씨 지역", Modifier.padding(top = 6.dp, bottom = 8.dp),
                fontWeight = FontWeight.Bold, color = Tokens.text, fontSize = 18.sp)
            commonCities.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { city ->
                        val active = city == state.city
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(if (active) Tokens.tint else Tokens.cardAlt)
                            .clickable(enabled = !searching && !state.loading) { choose(city) }.heightIn(min = 46.dp),
                            contentAlignment = Alignment.Center) {
                            Text(city.name, fontWeight = FontWeight.SemiBold,
                                color = if (active) Tokens.accent else Tokens.text, fontSize = 15.sp)
                        }
                    }
                }
            }
            OutlinedTextField(value = query, onValueChange = {
                query = it.take(40)
                results = null
                failed = false
            }, singleLine = true, readOnly = searching,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                placeholder = { Text("시·군·구 또는 동 검색  예) 수지구", fontSize = 14.sp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                trailingIcon = {
                    TextButton(onClick = ::search, enabled = canSearch) { Text(if (searching) "검색 중" else "검색") }
                })
            if (failed || results?.isEmpty() == true) {
                Text(if (failed) "지역 검색에 실패했어요. 다시 시도해 주세요." else "검색 결과가 없어요. 시·군 이름으로 찾아보세요.",
                    Modifier.padding(vertical = 8.dp), fontSize = 14.sp, color = Tokens.subdued)
            }
        }
        items(results.orEmpty()) { city ->
            Column(Modifier.fillMaxWidth().clickable(enabled = !state.loading) { choose(city) }.padding(vertical = 12.dp)) {
                Text(city.name, fontSize = 16.sp, color = Tokens.text, fontWeight = FontWeight.SemiBold)
                if (city.region.isNotBlank()) Text(city.region, fontSize = 14.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, color = Tokens.subdued)
            }
        }
        item {
            WeatherSourceSettings(model, state)
        }
    }
}

@Composable
private fun WeatherSourceSettings(model: WeatherModel, state: WeatherState) {
    val handler = LocalUriHandler.current
    var showKey by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ runCatching { handler.openUri(WeatherSource.NURI.link) } }) {
                Text("기상청 날씨누리", fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            TextButton({ showKey = true }, enabled = !state.loading) {
                Text(if (state.configured) "인증키 관리" else "OpenAPI 인증키 등록", fontSize = 14.sp)
            }
        }
    }
    if (showKey) {
        var input by remember { mutableStateOf("") }
        ConsoleDialog("기상청 OpenAPI", onDismiss = { showKey = false }, action = "확인 후 저장",
            enabled = input.isNotBlank() && !state.loading, onConfirm = {
                model.setServiceKey(input.trim())
                input = ""
                showKey = false
            }) {
            item {
                Text("‘기상청 단기예보 조회서비스’ 일반 인증키를 입력하세요. 연결에 성공하면 이 기기에 암호화해 저장해요.",
                    fontSize = 15.sp, color = Tokens.subdued)
                TextButton({ runCatching { handler.openUri(WeatherSource.DATA_GO_KR.link) } }) {
                    Text("공공데이터포털에서 활용 신청")
                }
                OutlinedTextField(input, onValueChange = { input = it.take(512) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp),
                    placeholder = { Text(if (state.configured) "새 일반 인증키" else "일반 인증키") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
                Text("키가 없거나 OpenAPI가 응답하지 않으면 기상청 날씨누리에서 조회해요.",
                    Modifier.padding(top = 14.dp), fontSize = 14.sp, color = Tokens.subdued)
            }
            if (state.configured) item {
                TextButton({
                    model.setServiceKey(null)
                    showKey = false
                }, enabled = !state.loading, modifier = Modifier.fillMaxWidth()) {
                    Text("인증키 삭제하고 날씨누리 사용", color = Tokens.danger)
                }
            }
        }
    }
}
