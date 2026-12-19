package com.nimdroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nimdroid.BuildConfig
import com.nimdroid.access.NimAccessibilityService
import com.nimdroid.agent.AgentBus
import com.nimdroid.agent.AgentState
import com.nimdroid.data.SettingsStore
import com.nimdroid.service.AgentService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            // user denied; nothing else to do
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestMicrophoneIfNeeded()
        setContent {
            MaterialTheme {
                MainScreen()
            }
        }
    }

    private fun requestMicrophoneIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Composable
    fun MainScreen() {
        val sessionActive by AgentBus.sessionActive.collectAsState()
        val state by AgentBus.state.collectAsState()
        val transcript by AgentBus.transcript.collectAsState()
        val partial by AgentBus.partialTranscript.collectAsState()
        val lastAction by AgentBus.lastAction.collectAsState()
        val log by AgentBus.log.collectAsState()

        var showSettings by remember { mutableStateOf(false) }

        Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Nimdroid ${BuildConfig.VERSION_NAME}",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (sessionActive) "Session: ${state.name}" else "Session: idle",
                    color = if (sessionActive) Color(0xFF1B8A3D) else Color.Gray
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startSession() }, enabled = !sessionActive) {
                        Text("Start")
                    }
                    Button(onClick = { AgentService.stop(this@MainActivity) }, enabled = sessionActive) {
                        Text("Stop")
                    }
                }

                if (transcript.isNotBlank()) {
                    Text("Heard: $transcript", fontWeight = FontWeight.Medium)
                }
                if (partial.isNotBlank()) {
                    Text("Live: $partial ...", color = Color(0xFF666666))
                }
                if (lastAction.isNotBlank?ô¤ì(€€€€€€€€€€€€€€€€€€€Q•áÐ ‰1…ÍÐ…Ñ¥½¸è€‘±…ÍÑÑ¥½¸ˆ°½±½È€ô½±½È ÁáÄÈáÍ¤¤(€€€€€€€€€€€€€€€ô((€€€€€€€€€€€€€€€Q•áÐ ‰1½œˆ°™½¹Ñ]•¥¡Ð€ô½¹Ñ]•¥¡Ð¹	½±¤(€€€€€€€€€€€€€€€½±Õµ¸ (€€€€€€€€€€€€€€€€€€€µ½‘¥™¥•È€ô5½‘¥™¥•È(€€€€€€€€€€€€€€€€€€€€€€€€¹Ý•¥¡Ð Å˜¤(€€€€€€€€€€€€€€€€€€€€€€€€¹™¥±±5…á]¥‘Ñ  ¤(€€€€€€€€€€€€€€€€€€€€€€€€¹‰…­É½Õ¹¡½±½È ÁáÉÉÈ¤¤(€€€€€€€€€€€€€€€€€€€€€€€€¹Á…‘‘¥¹œ à¹‘À¤(€€€€€€€€€€€€€€€€€€€€€€€€¹Ù•ÉÑ¥…±MÉ½±°¡É•µ•µ‰•ÉMÉ½±±MÑ…Ñ” ¤¤(€€€€€€€€€€€€€€€€¤ì(€€€€€€€€€€€€€€€€€€€™½È€¡±¥¹”¥¸±½œ¤ì(€€€€€€€€€€€€€€€€€€€€€€€Q•áÐ¡±¥¹”°™½¹ÑM¥é”€ô€ÄÄ¹ÍÀ°½±½È€ô½±½È ÁáÌÌÌÌÌÌ¤¤(€€€€€€€€€€€€€€€€€€€ô(€€€€€€€€€€€€€€€ô((€€€€€€€€€€€€€€€I½Ü¡¡½É¥é½¹Ñ…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤¤ì(€€€€€€€€€€€€€€€€€€€=ÕÑ±¥¹•‘	ÕÑÑ½¸¡½¹±¥¬€ôìÍ¡½ÝM•ÑÑ¥¹Ì€ôÑÉÕ”ô¤ìQ•áÐ ‰M•ÑÑ¥¹Ìˆ¤ô(€€€€€€€€€€€€€€€€€€€=ÕÑ±¥¹•‘	ÕÑÑ½¸¡½¹±¥¬€ôì½Á•¹•ÍÍ¥‰¥±¥Ñä ¤ô¤ìQ•áÐ ‰•ÍÍ¥‰¥±¥Ñäˆ¤ô(€€€€€€€€€€€€€€€ô(€€€€€€€€€€€ô(€€€€€€€ô((€€€€€€€¥˜€¡Í¡½ÝM•ÑÑ¥¹Ì¤ì(€€€€€€€€€€€M•ÑÑ¥¹Í¥…±½œ¡½¹¥Íµ¥ÍÌ€ôìÍ¡½ÝM•ÑÑ¥¹Ì€ô™…±Í”ô¤(€€€€€€€ô((€€€€€€€1…Õ¹¡•‘™™•Ð¡U¹¥Ð¤ì(€€€€€€€€€€€•¹Ñ	ÕÌ¹ÍÑ…Ñ”¹½±±•Ñ1…Ñ•ÍÐì€¼¨¹¼µ½À°‘É¥Ù•ÌÉ•½µÁ½Í¥Ñ¥½¸€¨¼ô(€€€€€€€ô(€€€ô((€€€½µÁ½Í…‰±”(€€€™Õ¸M•ÑÑ¥¹Í¥…±½œ¡½¹¥Íµ¥ÍÌè€ ¤€´øU¹¥Ð¤ì(€€€€€€€Ù…°ÍÑ½É”€ôÉ•µ•µ‰•ÈìM•ÑÑ¥¹ÍMÑ½É”¡Ñ¡¥Í5…¥¹Ñ¥Ù¥Ñä¤ô(€€€€€€€Ù…°Í½Á”€ôÉ•µ•µ‰•É½É½ÕÑ¥¹•M½Á” ¤(€€€€€€€Ù…È…Á¥-•ä‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹…Á¥-•ä¤ô(€€€€€€€Ù…ÈÙ¥Í¥½¹5½‘•°‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹Ù¥Í¥½¹5½‘•°¤ô(€€€€€€€Ù…ÈÙ¥Í¥½¹Q•ÍÑMÑ…ÑÕÌ‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜ ˆˆ¤ô(€€€€€€€Ù…È…ÍÉ!½ÍÐ‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹…ÍÉ!½ÍÐ¤ô(€€€€€€€Ù…È±…¹Õ…”‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹±…¹Õ…”¤ô(€€€€€€€Ù…È…ÍÉÕ¹Ñ¥½¹%‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹…ÍÉÕ¹Ñ¥½¹%¤ô(€€€€€€€Ù…È…ÍÉÕ¹Ñ¥½¹9…µ”‰äÉ•µ•µ‰•ÈìµÕÑ…‰±•MÑ…Ñ•=˜¡ÍÑ½É”¹…ÍÉÕ¹Ñ¥½¹9…µ”¤ô((€€€€€€€±•ÉÑ¥…±½œ (€€€€€€€€€€€½¹¥Íµ¥ÍI•ÅÕ•ÍÐ€ô½¹¥Íµ¥ÍÌ°(€€€€€€€€€€€Ñ¥Ñ±”€ôìQ•áÐ ‰M•ÑÑ¥¹Ìˆ¤ô°(€€€€€€€€€€€Ñ•áÐ€ôì(€€€€€€€€€€€€€€€½±Õµ¸¡Ù•ÉÑ¥…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤¤ì(€€€€€€€€€€€€€€€€€€€=ÕÑ±¥¹•‘Q•áÑ¥•±¡Ù…±Õ”€ô…Á¥-•ä°½¹Y…±Õ•¡…¹”€ôì…Á¥-•ä€ô¥Ðô°±…‰•°€ôìQ•áÐ ‰9Y%%A$­•äˆ¤ô¤(€€€€€€€€€€€€€€€€€€€=ÕÑ±¥¹•‘Q•áÑ¥•±¡Ù…±Õ”€ôÙ¥Í¥½¹5½‘•°°½¹Y…±Õ•¡…¹”€ôìÙ¥Í¥½¹5½‘•°€ô¥Ðô°±…‰•°€ôìQ•áÐ ‰Y¥Í¥½¸µ½‘•°ˆ¤ô¤(€€€€€€€€€€€€€€€€€€€I½Ü¡¡½É¥é½¹Ñ…±ÉÉ…¹•µ•¹Ð€ôÉÉ…¹•µ•¹Ð¹ÍÁ…•‘	ä à¹‘À¤°Ù•ÉÑ¥…±±¥¹µ•¹Ð€ô±¥¹µ•¹Ð¹•¹Ñ•ÉY•ÉÑ¥…±±ä¤ì(€€€€€€€€€€€€€€€€€€€€€€€	ÕÑÑ½¸¡½¹±¥¬€ôì(€€€€€€€€€€€€€€€€€€€€€€€€€€€Í½Á”¹±…Õ¹ ì(€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€Ù¥Í¥½¹Q•ÍÑMÑ…ÑÕÌ€ô€‰Q•ÍÑ¥¹œ¸¸¸ˆ(€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€Ù¥Í¥½¹Q•ÍÑMÑ…ÑÕÌ€ô½´¹¹¥µ‘É½¥¹¹¥Ù¥‘¥„¹9¥µ¡…Ñ±¥•¹Ð¹Ñ•ÍÑ5½‘•°¡…Á¥-•ä°Ù¥Í¥½¹5½‘•°¤(€€€€€€€€€€€€€€€€€€€€€€€€€€€ô(€€€€€€€€€€€€€€€€€€€€€€€ô¤ìQ•áÐ ‰Q•ÍÐµ½‘•°ˆ¤ô(€€€€€€€€€€€€€€€€€€€€€€€¥˜€¡Ù¥Í¥½¹Q•ÍÑMÑ…ÑÕÌ¹¥Í9½Ñ	±…¹¬ÿÒ’°¢FW‡B‡f—6–öåFW7E7FGW2ÂföçE6—¦RÒ"ç7Â6öÆ÷"Ò6öÆ÷"äw&’¢Ð¢Ð¢÷WFÆ–æVEFW‡Df–VÆB‡fÇVRÒ7$†÷7BÂöåfÇVT6†ævRÒ²7$†÷7BÒ—BÒÂÆ&VÂÒ²FW‡B‚$5"†÷7B"’Ò¢÷WFÆ–æVEFW‡Df–VÆB‡fÇVRÒÆæwVvRÂöåfÇVT6†ævRÒ²ÆæwVvRÒ—BÒÂÆ&VÂÒ²FW‡B‚$ÆæwVvR†"öVâög"’"’Ò¢÷WFÆ–æVEFW‡Df–VÆB‡fÇVRÒ7$gVæ7F–öä–BÂöåfÇVT6†ævRÒ²7$gVæ7F–öä–BÒ—BÒÂÆ&VÂÒ²FW‡B‚$5"gVæ7F–öâ–B†&Ææ²ÒWFò’"’Ò¢÷WFÆ–æVEFW‡Df–VÆB‡fÇVRÒ7$gVæ7F–öäæÖRÂöåfÇVT6†ævRÒ²7$gVæ7F–öäæÖRÒ—BÒÂÆ&VÂÒ²FW‡B‚$5"gVæ7F–öâæÖR"’Ò¢76W"„ÖöF–f–W"æ†V–v‡BƒBæG’¢FW‡B‚$FVBgVæ7F–öâ–G3¢G·7F÷&RæFVD7$gVæ7F–öä–G2ç6—¦WÒ"ÂföçE6—¦RÒç7Â6öÆ÷"Ò6öÆ÷"äw&’¢FW‡D'WGFöâ†öä6Æ–6²Ò°¢7F÷&RæFVD7$gVæ7F–öä–G2ÒV×G•6WB‚¢7$gVæ7F–öä–BÒ7F÷&Ræ7$gVæ7F–öä–B ¢Ò’²FW‡B‚$6ÆV"FVB–G2"’Ð¢FW‡D'WGFöâ†öä6Æ–6²Ò°¢7F÷&Ræ7$gVæ7F–öä–BÒ" ¢7F÷&Ræ7$gVæ7F–öäæÖRÒ" ¢7$gVæ7F–öä–BÒ" ¢7$gVæ7F–öäæÖRÒ" ¢Ò’²FW‡B‚%&Vg&W6‚gVæ7F–öâ–B"’Ð¢Ð¢ÒÀ¢6öæf—&Ô'WGFöâÒ°¢'WGFöâ†öä6Æ–6²Ò°¢7F÷&Ræ”¶W’Ò”¶W¢7F÷&Rçf—6–öäÖöFVÂÒf—6–öäÖöFVÀ¢7F÷&Ræ7$†÷7BÒ7$†÷7@¢7F÷&RæÆæwVvRÒÆæwVvP¢7F÷&Ræ7$gVæ7F–öä–BÒ7$gVæ7F–öä–B ¢7F÷&Ræ7$gVæ7F–öäæÖRÒ7$gVæ7F–öäæÖP¢öäF—6Ö—72‚¢Ò’²FW‡B‚%6fR"’Ð¢ÒÀ¢F—6Ö—74'WGFöâÒ²FW‡D'WGFöâ†öä6Æ–6²ÒöäF—6Ö—72’²FW‡B‚$6æ6VÂ"’ÒÐ¢¢Ð ¢&—fFRgVâ7F'E6W76–öâ‚’°¢–b‚æ–Ô66W76–&–Æ—G•6W'f–6Ræ—46öææV7FVB‚’’°¢÷Vä66W76–&–Æ—G’‚¢&WGW&à¢Ð¢fÂ&ö¦V7F–öäÖævW"ÒvWE7—7FVÕ6W'f–6R†æG&ö–BæÖVF–ç&ö¦V7F–öâäÖVF–&ö¦V7F–öäÖævW#£¦6Æ72æ¦f¢fÂ–çFVçBÒ&ö¦V7F–öäÖævW"æ7&VFU67&VVä6GW&T–çFVçB‚¢67&VVä6GW&TÆVæ6†W"æÆVæ6‚†–çFVçB¢Ð ¢&—fFRfÂ67&VVä6GW&TÆVæ6†W"Ò&Vv—7FW$f÷$7F—f—G•&W7VÇB€¢7F—f—G•&W7VÇD6öçG&7G2å7F'D7F—f—G”f÷%&W7VÇB‚¢’²&W7VÇBÓà¢–b‡&W7VÇBç&W7VÇD6öFRÓÒ$U5TÅEôô²bb&W7VÇBæFFÒçVÆÂ’°¢vVçE6W'f–6Rç7F'B‡F†—2Â&W7VÇBç&W7VÇD6öFRÂ&W7VÇBæFF¢Ð¢Ð ¢&—fFRgVâ÷Vä66W76–&–Æ—G’‚’°¢7F'D7F—f—G’„–çFVçB…6WGF–æw2ä5D”ôåô44U54”$”Ä•E•õ4UED”äu2’¢Ð§Ð