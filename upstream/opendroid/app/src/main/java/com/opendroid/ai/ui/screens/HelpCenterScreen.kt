package com.opendroid.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendroid.ai.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpCenterScreen(
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "HELP CENTER",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 20.sp,
                        letterSpacing = 2.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            // Header card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AccentCyan.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = CardBackground)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.HelpOutline,
                            contentDescription = "Help",
                            tint = AccentCyan,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "How can we help?",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                text = "Quick answers to common questions",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            item {
                PolicySection(
                    title = "GETTING STARTED",
                    content = "1. Launch AME and complete the onboarding setup\n" +
                            "2. Grant only the permissions you want Ameila to use (microphone, accessibility, etc.)\n" +
                            "3. Go to Settings and enter your LLM provider API key or configure an on-device model\n" +
                            "4. Start talking or typing commands to Ameila!\n\n" +
                            "Tip: Google Gemini and on-device LiteRT models are both supported in Settings."
                )
            }

            item {
                PolicySection(
                    title = "VOICE COMMANDS",
                    content = "AME listens locally on-device for \"Hey Ameila\" or \"Hey AME\" only when wake mode is explicitly enabled.\n\n" +
                            "Examples of what you can say:\n\n" +
                            "• \"Hey Ameila, send a WhatsApp message to Mom saying I'll be late\"\n" +
                            "• \"Set an alarm for 7 AM tomorrow\"\n" +
                            "• \"Turn on the flashlight\"\n" +
                            "• \"What's the weather like today?\"\n" +
                            "• \"Play some music on Spotify\"\n" +
                            "• \"Call John\"\n" +
                            "• \"Take a screenshot\""
                )
            }

            item {
                PolicySection(
                    title = "SETTING UP API KEYS",
                    content = "AME uses your configured cloud API key or on-device model to power Ameila:\n\n" +
                            "1. Go to Settings → Provider API Keys\n" +
                            "2. Enter your API key for the provider you want to use\n" +
                            "3. Select that provider from the \"Active Brain Provider\" dropdown\n\n" +
                            "Supported providers:\n" +
                            "• Google Gemini (recommended for beginners)\n" +
                            "• OpenAI (GPT-4, GPT-3.5)\n" +
                            "• Anthropic Claude\n" +
                            "• Groq (fast inference)\n" +
                            "• Mistral AI, OpenRouter, Together AI, Cohere, DeepSeek, Opencode-Go\n" +
                            "• Ollama (fully local, no API key needed)"
                )
            }

            item {
                PolicySection(
                    title = "ACCESSIBILITY SERVICE",
                    content = "The Accessibility Service lets AME automate approved taps and text input in other apps (e.g., drafting WhatsApp messages).\n\n" +
                            "To enable it:\n" +
                            "1. Go to Android Settings → Accessibility\n" +
                            "2. Find \"AME\" in Installed Services\n" +
                            "3. Toggle it ON\n\n" +
                            "Note: This is optional. Without it, AME will still open apps when asked cleanly."
                )
            }

            item {
                PolicySection(
                    title = "MACROS & AUTOMATION",
                    content = "You can create macros to run multiple actions in sequence:\n\n" +
                            "• Go to the Macros tab\n" +
                            "• Create a new macro with a name and list of steps\n" +
                            "• Schedule macros with cron expressions for timed automation\n\n" +
                            "Example: Create a \"Good Morning\" macro that turns on lights, reads the weather, and plays your favorite playlist."
                )
            }

            item {
                PolicySection(
                    title = "MEMORY SYSTEM",
                    content = "AME maintains 4 types of local memory for Ameila:\n\n" +
                            "• Working Memory — Current session context (auto-cleared)\n" +
                            "• Episodic Memory — Conversation history\n" +
                            "• Semantic Memory — Facts about you (name, preferences)\n" +
                            "• Procedural Memory — Learned task patterns\n\n" +
                            "You can view and clear any memory type from the Memory tab."
                )
            }

            item {
                PolicySection(
                    title = "TROUBLESHOOTING",
                    content = "\"Ameila isn't responding\"\n" +
                            "→ Check that your API key is valid and the provider is reachable.\n\n" +
                            "\"Voice commands don't work\"\n" +
                            "→ Make sure microphone permission is granted and the service is running.\n\n" +
                            "\"WhatsApp messages aren't sending automatically\"\n" +
                            "→ Enable the Accessibility Service in Android Settings.\n\n" +
                            "\"App crashes on startup\"\n" +
                            "→ Clear app data and re-enter your settings. Your API keys are encrypted and will need to be re-entered."
                )
            }

            item {
                PolicySection(
                    title = "CONTACT & UPSTREAM FOUNDATION",
                    content = "• GitHub (AME): github.com/Z-A-R-R-O/ame-andriod\n" +
                            "• Upstream OpenDroid foundation: github.com/JMAN730/opendroid\n" +
                            "• Security: Report vulnerabilities privately through GitHub Security Advisories.\n\n" +
                            "AME preserves OpenDroid's Apache License 2.0 foundation and open-source attribution."
                )
            }
        }
    }
}
