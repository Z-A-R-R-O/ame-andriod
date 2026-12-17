package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion

/**
 * Curated prompt bank, blind audition deck, and HEAR II 50-utterance real-mic acceptance sheet
 * for Operation SOUL (BLOOM II x WHITE IV x HEAR II).
 */
data class AuditionPrompt(
    val id: String,
    val category: String,
    val text: String
)

data class RealMicAcceptancePrompt(
    val id: String,
    val scenarioCategory: String,
    val expectedPhrase: String,
    val suggestedLanguageCode: String = ""
)

data class BlindAuditionSlot(
    val blindCode: String,
    val profile: KokoroVoiceProfile,
    val expressionMode: WhiteExpressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
    val engineSummary: String,
    val capabilityHonestyNote: String,
    val supportsNativeTags: Boolean,
    val useOmniVoice: Boolean = false,
    val omniVoiceIdentityId: String = ResonanceIdentityCatalog.PROVISIONAL_DEFAULT_ID,
    val omniVoiceGenerationMode: OmniVoiceGenerationMode = OmniVoiceGenerationMode.NATURAL
)

data class ExpressionCategoryPreview(
    val id: String,
    val label: String,
    val samplePhrase: String,
    val emotion: TentativeEmotion,
    val personalityMode: AmePersonalityMode,
    val eventType: ExpressionEventType?
)

data class AuditionRating(
    val blindCode: String,
    val stars: Int = 0,
    val lastLatencyMs: Long? = null,
    val notes: String = ""
)

object VoiceAuditionCatalog {

    /** 42 expressive audition prompts covering all 20 named phrases + transitions, vowels, multilingual, storytelling & tech. */
    val PROMPTS: List<AuditionPrompt> = listOf(
        // Required 1-20 core expressive phrases
        AuditionPrompt("soul_01_aww_thanks", "Aww + Gratitude", "Awwwwww! Haha... thank youuuu, Zarrooo!"),
        AuditionPrompt("soul_02_cute", "So Cute", "Hehehe... that's so cuteeee!"),
        AuditionPrompt("soul_03_surprise", "Oh Surprise", "Ohhhhh! Reallyyyy?!"),
        AuditionPrompt("soul_04_celebrate", "Yesss Celebrate", "Yessssss! We finally did it!"),
        AuditionPrompt("soul_05_hmm_wait", "Thoughtful Pause", "Hmmmmmm... waittt, let me think."),
        AuditionPrompt("soul_06_greeting", "Playful Greeting", "Heyyyy, Zarrooo! How was your day?"),
        AuditionPrompt("soul_07_comfort_aww", "Comfort Aww", "Awwww... what happened?"),
        AuditionPrompt("soul_08_haha_tease", "Playful Haha", "Haha! You're really something, aren't you?"),
        AuditionPrompt("soul_09_heyy_protest", "Playful Protest", "Heeyyyy! That's not fair!"),
        AuditionPrompt("soul_10_oooh", "Realization Ooooh", "Ooooh! Now I understand."),
        AuditionPrompt("soul_11_thank_sweet", "Warm Gratitude", "Thank youuuu! That's really sweet."),
        AuditionPrompt("soul_12_nooo_laugh", "Nooo Laugh", "Nooooo! Haha, you didn't actually do that!"),
        AuditionPrompt("soul_13_wait_really", "Quick Surprise", "Waittt... really?"),
        AuditionPrompt("soul_14_goodnight", "Soft Goodnight", "Goodnighttt, Zarrooo. Sleep well, okay?"),
        AuditionPrompt("soul_15_hehe_glad", "Gentle Hehe", "Hehe... I'm glad I could help."),
        AuditionPrompt("soul_16_long_day", "Gentle Care", "Awww... you've had a long day."),
        AuditionPrompt("soul_17_whaaat", "Excited Whaaat", "Whaaaat?! That's amazing!"),
        AuditionPrompt("soul_18_hahaha_funny", "Joyful Hahaha", "Hahahaha! Okay, that was actually funny."),
        AuditionPrompt("soul_19_listen", "Call Name Warm", "Zarrooo... listen to this!"),
        AuditionPrompt("soul_20_better_way", "Constructive Hmm", "Hmmmm... I think there's a better way."),
        // 21-42 Extended SOUL transitions, vowels, multilingual, technical, storytelling & relaxed speech
        AuditionPrompt("soul_21_transition_tease", "Emotional Transition", "Heyyy! Wait... are you serious right now? Awwww, okay, that's actually kind of sweet."),
        AuditionPrompt("soul_22_silly_comeback", "Mischievous Tease", "Heeyyyy! Haha! I'm not sillyyy... okay, maybe a little."),
        AuditionPrompt("soul_23_achievement_duo", "Achievement Duo", "Whaaaat?! Yesssss! Haha, Zarrooo, we actually did it!"),
        AuditionPrompt("soul_24_exhausting_care", "Deep Comfort", "Awwww... Zarro. That sounds exhausting. Wanna tell me what happened?"),
        AuditionPrompt("soul_25_welcome_giggle", "Giggle Welcome", "Hehehe... you're welcomeee! I'm glad I could help."),
        AuditionPrompt("soul_26_excited_hi", "Excited Greeting", "Hiiiiiii! Guess what I just figured out!"),
        AuditionPrompt("soul_27_vowel_sooo", "Sustained Vowel", "That looks sooooo clean, Zarro!"),
        AuditionPrompt("soul_28_giggle_short", "Soft Giggle", "Hehe... oops, I caught myself smiling at that bug fix."),
        AuditionPrompt("soul_29_sigh_relief", "Relief Sigh", "Phew... Awww, finally that build passed without errors."),
        AuditionPrompt("soul_30_curious_followup", "Curious Follow-Up", "Ooooh! Waittt, what happened next? Tell meee!"),
        AuditionPrompt("soul_31_story_rain", "Storytelling Rain", "The rain tapped softly against the window, and for the first time all week, everything felt peaceful."),
        AuditionPrompt("soul_32_story_night", "Storytelling Stars", "Slowly, the streetlights flickered on down the quiet road, turning every puddle into warm gold."),
        AuditionPrompt("soul_33_long_reflect", "Long Conversation", "Honestly, you pushed through a massive milestone today. Take a breath, grab some water, and let tomorrow wait for five minutes."),
        AuditionPrompt("soul_34_tech_privacy", "Tech Explanation", "The local pipeline keeps your audio strictly in memory, so offline inference stays fast and private."),
        AuditionPrompt("soul_35_tech_gpu", "Tech Architecture", "LiteRT executes Kokoro on the Xclipse GPU using FP16 kernels, while audio capture runs on an isolated single-owner thread."),
        AuditionPrompt("soul_36_honest_pushback", "Constructive Honesty", "Waittt... I wouldn't ship that shortcut tonight. If permission revokes mid-stream, it might leave an orphaned session."),
        AuditionPrompt("soul_37_calm_exam", "Calm Exam Support", "Breathe slowly, okay? You already understand the hardest part; let's review just two key formulas together."),
        AuditionPrompt("soul_38_multilingual_ta", "Tanglish Expression", "Heyyy Zarro! Konjam rest eduthuko, don't stress too much tonight."),
        AuditionPrompt("soul_39_multilingual_hi", "Hinglish Expression", "Arre Zarro, tension mat lo! We will debug it calmly together."),
        AuditionPrompt("soul_40_multilingual_tl", "Taglish Expression", "Kaya mo yan, Zarro! Pahinga muna saglit, okay?"),
        AuditionPrompt("soul_41_ordinary_relax", "Relaxed Ordinary", "Yeah, I synced the timer for six thirty tomorrow morning and left your battery notes untouched."),
        AuditionPrompt("soul_42_identity_honest", "AME & Ameila Identity", "I'm Ameila inside AME, built on Zenro's OpenDroid foundation, running locally to keep things fast and private for Zarro.")
    )

    /** 50-utterance HEAR II Real Microphone Acceptance Script across required scenarios. */
    val REAL_MIC_TEST_PROMPTS: List<RealMicAcceptancePrompt> = listOf(
        // Quiet room (1-5)
        RealMicAcceptancePrompt("rm_01", "Quiet Room", "Hey Ame, what time is my morning alarm set for?"),
        RealMicAcceptancePrompt("rm_02", "Quiet Room", "Open settings and check battery usage."),
        RealMicAcceptancePrompt("rm_03", "Quiet Room", "Hi Ame, how was your morning?"),
        RealMicAcceptancePrompt("rm_04", "Quiet Room", "Set a timer for twelve minutes."),
        RealMicAcceptancePrompt("rm_05", "Quiet Room", "Remind me to drink water at nine."),
        // Background noise (6-10)
        RealMicAcceptancePrompt("rm_06", "Background Noise", "Turn off Bluetooth and enable Do Not Disturb."),
        RealMicAcceptancePrompt("rm_07", "Background Noise", "Ame, can you hear me clearly right now?"),
        RealMicAcceptancePrompt("rm_08", "Background Noise", "Send a quick message to Zarro later."),
        RealMicAcceptancePrompt("rm_09", "Background Noise", "Read my latest notifications cleanly."),
        RealMicAcceptancePrompt("rm_10", "Background Noise", "Stop talking and cancel the current task."),
        // Fast casual speech (11-15)
        RealMicAcceptancePrompt("rm_11", "Fast Casual", "Hey Ame check if Wi-Fi is connected and tell me fast."),
        RealMicAcceptancePrompt("rm_12", "Fast Casual", "Wait wait did that gradle build actually pass?"),
        RealMicAcceptancePrompt("rm_13", "Fast Casual", "Okay cool let's wrap this up and go sleep."),
        RealMicAcceptancePrompt("rm_14", "Fast Casual", "Can you look up my physics exam schedule?"),
        RealMicAcceptancePrompt("rm_15", "Fast Casual", "Switch back to Ame White voice right now."),
        // Natural pauses & multi-clause (16-22)
        RealMicAcceptancePrompt("rm_16", "Natural Pause", "Hey Ame... um... remind me to review Kotlin flows tomorrow."),
        RealMicAcceptancePrompt("rm_17", "Natural Pause", "First open calendar... then check Friday afternoon."),
        RealMicAcceptancePrompt("rm_18", "Soft Speech", "Goodnight Ame, see you tomorrow morning."),
        RealMicAcceptancePrompt("rm_19", "Soft Speech", "Thank you so much for staying patient tonight."),
        RealMicAcceptancePrompt("rm_20", "Long Multi-Clause", "After I finish testing the microphone gain on Galaxy S24, remind me to generate the backup bundle."),
        RealMicAcceptancePrompt("rm_21", "Long Multi-Clause", "Check if offline Whisper Small is selected, turn on GTCRN denoising, and keep my dictionary rules intact."),
        RealMicAcceptancePrompt("rm_22", "Long Multi-Clause", "Tell me honestly whether the new latency feels faster or if there are still awkward pauses."),
        // Indian English (23-27)
        RealMicAcceptancePrompt("rm_23", "Indian English", "Ame, schedule a call with my college friend at six thirty PM."),
        RealMicAcceptancePrompt("rm_24", "Indian English", "Do one thing, check whether data is switched on or off."),
        RealMicAcceptancePrompt("rm_25", "Indian English", "Tomorrow morning I have a viva at nine, wake me up early."),
        RealMicAcceptancePrompt("rm_26", "Indian English", "Simply tell me the exact battery temperature right now."),
        RealMicAcceptancePrompt("rm_27", "Indian English", "I am getting confused with these two branches, help me check git status."),
        // Tamil & Tanglish (28-33)
        RealMicAcceptancePrompt("rm_28", "Tamil", "வணக்கம் அமே, எப்படி இருக்கீங்க?", "ta"),
        RealMicAcceptancePrompt("rm_29", "Tamil", "நாளைக்கு காலைல ஆறு மணிக்கு அலாரம் வை.", "ta"),
        RealMicAcceptancePrompt("rm_30", "Tamil", "இன்னைக்கு ரொம்ப டயர்டா இருக்கு.", "ta"),
        RealMicAcceptancePrompt("rm_31", "Tanglish", "Vanakkam Ame, konjam alarm set pannu six thirty ku."),
        RealMicAcceptancePrompt("rm_32", "Tanglish", "Inniku exam romba tough ah irundhuchu, tired ah iruku."),
        RealMicAcceptancePrompt("rm_33", "Tanglish", "Ame, phone charging percentage evlo iruku nu paaru."),
        // Hindi & Hinglish (34-39)
        RealMicAcceptancePrompt("rm_34", "Hindi", "नमस्ते अमे, आज मेरा दिन बहुत अच्छा रहा।", "hi"),
        RealMicAcceptancePrompt("rm_35", "Hindi", "कल सुबह सात बजे का अलार्म लगा दो।", "hi"),
        RealMicAcceptancePrompt("rm_36", "Hindi", "मुझे आज थोड़ा आराम चाहिए।", "hi"),
        RealMicAcceptancePrompt("rm_37", "Hinglish", "Haan Ame, kal subah exam ke liye reminder set kar do."),
        RealMicAcceptancePrompt("rm_38", "Hinglish", "Yaar ye bug phir se aa gaya, ek baar check karo."),
        RealMicAcceptancePrompt("rm_39", "Hinglish", "Ame aaj ka weather kaisa hai bahar?"),
        // Tagalog & Taglish (40-44)
        RealMicAcceptancePrompt("rm_40", "Tagalog", "Kamusta Ame, magandang gabi sa iyo.", "tl"),
        RealMicAcceptancePrompt("rm_41", "Tagalog", "Pakigising ako bukas ng alas sais ng umaga.", "tl"),
        RealMicAcceptancePrompt("rm_42", "Taglish", "Ame, paki-check naman yung schedule ko bukas."),
        RealMicAcceptancePrompt("rm_43", "Taglish", "Sobrang tired na ako today pero tapos na yung build!"),
        RealMicAcceptancePrompt("rm_44", "Taglish", "Salamat Ame, ang bilis ng response mo ngayon."),
        // Personal names, terminology, ambiguous, corrections (45-50)
        RealMicAcceptancePrompt("rm_45", "Personal Name Guard", "Hey Ame, my name is Zarro and my project is Zenro."),
        RealMicAcceptancePrompt("rm_46", "Third-Person Amy Guard", "Call Amy at five PM about the lab notes."),
        RealMicAcceptancePrompt("rm_47", "Project Terminology", "OpenDroid foundation with LiteRT GPU Kokoro and Sherpa ONNX."),
        RealMicAcceptancePrompt("rm_48", "Ambiguous Zero Guard", "Zero percent packet loss and zero audio underruns reported."),
        RealMicAcceptancePrompt("rm_49", "Ambiguous Request", "Open that app and message her."),
        RealMicAcceptancePrompt("rm_50", "Explicit Correction", "No Ame, I said Zarro not Zara.")
    )

    val CATEGORY_PREVIEWS: List<ExpressionCategoryPreview> = listOf(
        ExpressionCategoryPreview("cat_aww", "Aww", "Awwwwww! Thank youuuu, Zarrooo!", TentativeEmotion.AFFECTIONATE, AmePersonalityMode.EVERYDAY, ExpressionEventType.AWW),
        ExpressionCategoryPreview("cat_giggle", "Giggle", "Hehehe... that's so cuteeee!", TentativeEmotion.AMUSEMENT, AmePersonalityMode.PLAYFUL, ExpressionEventType.GIGGLE),
        ExpressionCategoryPreview("cat_laugh", "Laugh", "Hahahaha! Okay, that was actually funny.", TentativeEmotion.EXCITED, AmePersonalityMode.PLAYFUL, ExpressionEventType.LAUGH),
        ExpressionCategoryPreview("cat_chuckle", "Chuckle", "[chuckle] Haha, you're really something!", TentativeEmotion.PLAYFUL, AmePersonalityMode.PLAYFUL, ExpressionEventType.CHUCKLE),
        ExpressionCategoryPreview("cat_gasp", "Huh / Gasp", "[gasp] Waittt... really?!", TentativeEmotion.SURPRISE, AmePersonalityMode.CURIOUS, ExpressionEventType.GASP),
        ExpressionCategoryPreview("cat_groan", "Groan", "[groan] Ughhh, that bug took forever!", TentativeEmotion.FRUSTRATED, AmePersonalityMode.EVERYDAY, ExpressionEventType.GROAN),
        ExpressionCategoryPreview("cat_sigh", "Sigh", "[sigh] Awwww... you've had a long day.", TentativeEmotion.CONCERN, AmePersonalityMode.CARING, ExpressionEventType.SIGH),
        ExpressionCategoryPreview("cat_hmm", "Hmm", "Hmmmmmm... waittt, let me think.", TentativeEmotion.THOUGHTFUL, AmePersonalityMode.THOUGHTFUL, ExpressionEventType.HUM),
        ExpressionCategoryPreview("cat_gratitude", "Gratitude", "Thank youuuu! That's really sweet of you, Zarro.", TentativeEmotion.GRATITUDE, AmePersonalityMode.CARING, ExpressionEventType.AWW),
        ExpressionCategoryPreview("cat_celebration", "Celebration", "Hahahaha! Yessssss! We finally did it!", TentativeEmotion.EXCITED, AmePersonalityMode.CELEBRATION, ExpressionEventType.LAUGH),
        ExpressionCategoryPreview("cat_comfort", "Comfort", "[sigh] I'm right here with you, Zarro. Take your time.", TentativeEmotion.SAD, AmePersonalityMode.CARING, ExpressionEventType.SIGH),
        ExpressionCategoryPreview("cat_normal", "Normal", "Everything is ready on your Galaxy S24 whenever you need me.", TentativeEmotion.FOCUSED, AmePersonalityMode.FOCUSED, null)
    )

    val AUDITION_CANDIDATES: List<KokoroVoiceProfile> = listOf(
        KokoroVoiceProfile.AME_WHITE
    )

    /** 10 mandatory Section 27 listening comparison prompts (White vs CADENCE White vs OmniVoice Adaptive/Ultra). */
    val SECTION_27_COMPARISON_PROMPTS: List<AuditionPrompt> = listOf(
        AuditionPrompt("s27_01", "Warm Greeting", "Heyyyy, Zarrooo! How was your day?"),
        AuditionPrompt("s27_02", "Aww + Gratitude", "Awwwwww! Haha... thank youuuu, Zarrooo!"),
        AuditionPrompt("s27_03", "Playful So Cute", "Hehehe... that's so cuteeee!"),
        AuditionPrompt("s27_04", "Oh Surprise", "Ohhhhh! Reallyyyy?!"),
        AuditionPrompt("s27_05", "Yesss Celebrate", "Yessssss! We finally did it!"),
        AuditionPrompt("s27_06", "Comfort Exhausted", "Awww... what happened? You sound exhausted."),
        AuditionPrompt("s27_07", "Playful Protest", "Nooooo! Haha, you didn't actually say that!"),
        AuditionPrompt("s27_08", "Thoughtful Pause", "Hmmmmmm... waittt, let me think."),
        AuditionPrompt("s27_09", "Soft Goodnight", "Goodnighttt, Zarrooo. Rest well, okay?"),
        AuditionPrompt("s27_10", "Tech Clarity", "Your Galaxy S24 offline voice pipeline is running locally and securely right now.")
    )

    fun buildBlindDeck(
        installedProfiles: List<KokoroVoiceProfile>,
        shuffleSeed: Int = 42,
        omniVoiceInstalled: Boolean = false,
        selectedIdentity: VoiceIdentityProfile = ResonanceIdentityCatalog.findById(null)
    ): List<BlindAuditionSlot> {
        val baseProfile = installedProfiles.firstOrNull() ?: KokoroVoiceProfile.AME_WHITE
        val kokoroCapNote = VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID.honestyNote
        val omniCapNote = VoiceCapabilityRegistry.OMNIVOICE_ADAPTIVE.honestyNote

        val candidates = mutableListOf<BlindAuditionSlot>()
        if (installedProfiles.isNotEmpty()) {
            val baseProfile = installedProfiles.first()
            WhiteExpressionMode.entries.forEach { mode ->
                candidates += BlindAuditionSlot(
                    blindCode = "Candidate",
                    profile = baseProfile,
                    expressionMode = mode,
                    engineSummary = "${mode.label} · ${mode.subtitle}",
                    capabilityHonestyNote = kokoroCapNote,
                    supportsNativeTags = mode == WhiteExpressionMode.WHITE_ALIVE_HYBRID
                )
            }
        }
        if (omniVoiceInstalled) {
            candidates += BlindAuditionSlot(
                blindCode = "Candidate",
                profile = baseProfile,
                expressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                engineSummary = "OmniVoice ${selectedIdentity.shortLabel} · Adaptive (${OmniVoiceGenerationMode.NATURAL.label})",
                capabilityHonestyNote = omniCapNote,
                supportsNativeTags = true,
                useOmniVoice = true,
                omniVoiceIdentityId = selectedIdentity.identityId,
                omniVoiceGenerationMode = OmniVoiceGenerationMode.NATURAL
            )
            candidates += BlindAuditionSlot(
                blindCode = "Candidate",
                profile = baseProfile,
                expressionMode = WhiteExpressionMode.WHITE_ALIVE_HYBRID,
                engineSummary = "OmniVoice ${selectedIdentity.shortLabel} · Expressive (10 steps)",
                capabilityHonestyNote = omniCapNote,
                supportsNativeTags = true,
                useOmniVoice = true,
                omniVoiceIdentityId = selectedIdentity.identityId,
                omniVoiceGenerationMode = OmniVoiceGenerationMode.EXPRESSIVE
            )
        }
        return candidates
            .shuffled(kotlin.random.Random(shuffleSeed))
            .mapIndexed { idx, slot ->
                val letter = ('A' + idx).toString()
                slot.copy(blindCode = "Mix $letter")
            }
    }
}
