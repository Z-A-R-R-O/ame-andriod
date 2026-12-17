package com.opendroid.ai.core.voice

/**
 * Curated prompt bank and blind audition deck for Operation WHITE IV x BLOOM.
 * Keeps candidate labels concealed until Zarro reveals them after listening and rating.
 */
data class AuditionPrompt(
    val id: String,
    val category: String,
    val text: String
)

data class BlindAuditionSlot(
    val blindCode: String,
    val profile: KokoroVoiceProfile,
    val engineSummary: String,
    val supportsNativeTags: Boolean
)

data class AuditionRating(
    val blindCode: String,
    val stars: Int = 0,
    val lastLatencyMs: Long? = null,
    val notes: String = ""
)

object VoiceAuditionCatalog {

    val PROMPTS: List<AuditionPrompt> = listOf(
        AuditionPrompt(
            id = "playful_greeting",
            category = "Playful Greeting",
            text = "Heyyyy, Zarrooo! How was your day?"
        ),
        AuditionPrompt(
            id = "gentle_comfort",
            category = "Gentle Comfort",
            text = "Awww... what happened?"
        ),
        AuditionPrompt(
            id = "natural_laughter",
            category = "Natural Laughter",
            text = "Hehe, you're really something, aren't you?"
        ),
        AuditionPrompt(
            id = "excited_celebration",
            category = "Excited Celebration",
            text = "Yessss! We finally did it!"
        ),
        AuditionPrompt(
            id = "thoughtful_hesitation",
            category = "Thoughtful Hesitation",
            text = "Hmmmm... that's actually interesting."
        ),
        AuditionPrompt(
            id = "soft_goodnight",
            category = "Soft Everyday Goodnight",
            text = "Goodnighttt, Zarro. Rest well, okay?"
        ),
        AuditionPrompt(
            id = "storytelling",
            category = "Emotional Storytelling",
            text = "The rain tapped softly against the window, and for the first time all week, everything felt peaceful."
        ),
        AuditionPrompt(
            id = "professional_explain",
            category = "Professional Explanation",
            text = "The local pipeline keeps your audio strictly in memory, so offline inference stays fast and private."
        )
    )

    val AUDITION_CANDIDATES: List<KokoroVoiceProfile> = listOf(
        KokoroVoiceProfile.AME_WHITE,
        KokoroVoiceProfile.AF_BELLA,
        KokoroVoiceProfile.AF_SARAH,
        KokoroVoiceProfile.AF_NICOLE,
        KokoroVoiceProfile.BF_EMMA,
        KokoroVoiceProfile.SUPERTONIC_F1,
        KokoroVoiceProfile.SUPERTONIC_F2,
        KokoroVoiceProfile.SUPERTONIC_F3,
        KokoroVoiceProfile.SUPERTONIC_F4,
        KokoroVoiceProfile.AME_KITTEN_SPARK,
        KokoroVoiceProfile.AME_KITTEN_CALM
    )

    fun buildBlindDeck(
        installedProfiles: List<KokoroVoiceProfile>,
        shuffleSeed: Int = 42
    ): List<BlindAuditionSlot> {
        val shuffled = installedProfiles.shuffled(kotlin.random.Random(shuffleSeed))
        return shuffled.mapIndexed { idx, profile ->
            val letter = ('A' + idx).toString()
            val summary = when (profile.architecture) {
                TtsModelArchitecture.KOKORO_82M -> "Kokoro-82M (${profile.speakerKey})"
                TtsModelArchitecture.SUPERTONIC_3 -> "Supertonic 3 (${profile.speakerKey}, native <laugh>/<sigh>)"
                TtsModelArchitecture.KITTEN_V0_8 -> "KittenTTS Nano (${profile.speakerKey})"
            }
            BlindAuditionSlot(
                blindCode = "Voice $letter",
                profile = profile,
                engineSummary = summary,
                supportsNativeTags = profile.architecture == TtsModelArchitecture.SUPERTONIC_3
            )
        }
    }
}
