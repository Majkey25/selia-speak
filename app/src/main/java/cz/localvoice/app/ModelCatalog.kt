package cz.localvoice.app

import java.util.Locale

enum class ModelFamily { WHISPER, ZIPFORMER, NEMOTRON, PARAKEET, PARAKEET_UNIFIED, NEMO_CTC, MOONSHINE, OMNILINGUAL, VOXLINGUA, QWEN, GEMMA, HORIZON }

enum class ModelRole { ASR, LANGUAGE_DETECTOR, SEMANTIC, FORMATTER }

private const val FORMATTER_PACK_URL =
    "https://github.com/Majkey25/selia-speak/releases/download/v0.1.0-preview.27/tokenizer.pack"
private const val FASTCONFORMER_RELEASE = "https://github.com/Majkey25/selia-speak/releases/download/model-fastconformer-cs-ctc-int8-v1"
private const val FASTCONFORMER_MODEL_URL = "$FASTCONFORMER_RELEASE/fastconformer-cs-ctc-int8.onnx"
private const val FASTCONFORMER_TOKENS_URL = "$FASTCONFORMER_RELEASE/fastconformer-cs-ctc-tokens.txt"

data class ModelDecodeSpeed(val secondsPer30Seconds: Double, val device: String, val decodesPerClip: Int = 1) {
    init {
        require(secondsPer30Seconds.isFinite() && secondsPer30Seconds > 0 && device.isNotBlank() && decodesPerClip > 0) {
            "Invalid decode speed measurement"
        }
    }
}

data class ModelBenchmark(
    val language: String,
    val metric: String,
    val errorRate: Double, // WER/CER percentage; insertions can make it exceed 100.
    val dataset: String,
    val methodology: String,
    val sourceUrl: String,
    val decodeSpeed: ModelDecodeSpeed? = null,
    val sourceIsDataset: Boolean = false,
    val usesAudioFiles: Boolean = false,
) {
    init {
        require(language.isNotBlank() && metric in setOf("WER", "CER")) { "Invalid benchmark metric" }
        require(errorRate.isFinite() && errorRate >= 0) { "Invalid benchmark error rate" }
        require(dataset.isNotBlank() && methodology.isNotBlank() && sourceUrl.startsWith("https://")) {
            "Benchmark provenance is required"
        }
    }
}

data class ModelSpec(
    val id: String,
    val name: String,
    val family: ModelFamily,
    val role: ModelRole,
    val languages: Set<String>,
    val autoLanguage: Boolean,
    val languageIdentification: Boolean,
    val streaming: Boolean,
    val minRamBytes: Long?,
    val files: List<ModelFile>,
    val license: String,
    val sourceUrl: String,
    val benchmarks: List<ModelBenchmark> = emptyList(),
    val manualLanguage: Boolean = true,
    val languageVariants: Set<String> = languages,
) {
    val totalBytes: Long get() = files.sumOf(ModelFile::size)
    internal val directLivePreview: Boolean get() = streaming || id == ModelCatalog.ORUKEET_MODEL_ID

    init {
        require(id.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")) && id.length <= 80) { "Invalid model ID" }
        require(name.isNotBlank() && languages.size <= 2_500 && files.size in 1..8) { "Invalid model metadata" }
        require(languages.all(languagePattern::matches)) { "Invalid model language" }
        require(languageVariants.size <= 2_500 && languageVariants.all(languageVariantPattern::matches)) {
            "Invalid model language variant"
        }
        require(minRamBytes == null || minRamBytes > 0) { "Invalid model memory requirement" }
        require(license.isNotBlank() && sourceUrl.startsWith("https://")) { "Model provenance is required" }
        require(files.map(ModelFile::name).distinct().size == files.size) { "Duplicate model file" }
        files.forEach {
            require(it.name.matches(Regex("[a-z0-9][a-z0-9._-]{0,79}")) && ".." !in it.name) {
                "Invalid model filename"
            }
            require(it.size in 1..4_000_000_000L && it.sha256.matches(Regex("[a-f0-9]{64}"))) {
                "Invalid model integrity metadata"
            }
            val formatterAsset = role == ModelRole.FORMATTER && it.name == "tokenizer.pack" && it.url == FORMATTER_PACK_URL
            val fastConformerAsset = role == ModelRole.ASR && family == ModelFamily.NEMO_CTC &&
                id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID && (
                    it.name == "model.onnx" && it.url == FASTCONFORMER_MODEL_URL ||
                        it.name == "tokens.txt" && it.url == FASTCONFORMER_TOKENS_URL
                    )
            require(it.url.matches(Regex("https://huggingface\\.co/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+/resolve/[a-f0-9]{40}/[A-Za-z0-9._/-]+")) ||
                formatterAsset || fastConformerAsset) {
                "Model URL must use a pinned trusted revision"
            }
        }
    }

    private companion object {
        val languagePattern = Regex("[a-z]{2,3}")
        val languageVariantPattern = Regex("[a-z]{2,3}(?:-[A-Z][a-z]{3})?(?:-x-[a-z0-9]{1,8}(?:-[a-z0-9]{1,8})*)?")
    }
}

object ModelCatalog {
    internal const val ORUKEET_MODEL_ID = "orukeet-v0-1-0-int8"
    internal const val FASTCONFORMER_CZECH_MODEL_ID = "fastconformer-cs-ctc-int8"
    internal const val PARAKEET_V2_MODEL_ID = "parakeet-tdt-v2-int8"
    internal const val PARAKEET_V3_MODEL_ID = "parakeet-tdt-v3-int8"
    internal const val VOXLINGUA_MODEL_ID = "voxlingua107-ecapa-int8-lid"
    private const val VOXLINGUA_SOURCE = "https://huggingface.co/krut42/voice-lid-ecapa-voxlingua107"
    private const val VOXLINGUA_REVISION = "f050aac33e6908a2da7a74f6dde9790b79b69673"
    internal const val QWEN_17B_MODEL_ID = "qwen3-17b-editing"
    internal const val GEMMA_E2B_MODEL_ID = "gemma-4-e2b-editing"
    private const val GEMMA_SOURCE = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm"
    private const val GEMMA_REVISION = "2e12bfd869b2962984f97a1f2a26807316d534cc"
    private const val FORMATTER_SOURCE = "https://huggingface.co/Horizon-Labs/multilingual-punctuation-truecase-small"
    private const val FORMATTER_REVISION = "7659418dcd2c0e44ecc6da3ea92e8443e3cf0f85"
    private const val LARGE_LIVE_CLEANUP_MIN_RAM = 6L * 1_024 * 1_024 * 1_024
    // Gemma kept the long Czech passage and answered short edits faster than Qwen3 1.7B on Huawei. See docs/QA.md.
    const val DEFAULT_SEMANTIC_MODEL_ID = GEMMA_E2B_MODEL_ID
    internal const val MEMORY_DEVICE = "Huawei YAL-L21"
    // Peak memory each model added in a fresh process with ModelMemoryInstrumentedTest: speech models while
    // transcribing a short clip (one run), cleanup models while loading and making one short edit (higher of two
    // runs). Longer recordings and edits can use more. See docs/QA.md.
    internal val measuredMemoryKib: Map<String, Long> = mapOf(
        GEMMA_E2B_MODEL_ID to 3_233_668,
        QWEN_17B_MODEL_ID to 3_217_576,
        "qwen3-06b-editing" to 2_483_748,
        "zipformer-en-streaming" to 137_576,
        "moonshine-tiny-en-quantized" to 141_408,
        FASTCONFORMER_CZECH_MODEL_ID to 63_992,
        "whisper-base-int8" to 379_556,
        "parakeet-unified-en-560ms-int8" to 783_652,
        PARAKEET_V2_MODEL_ID to 741_492,
        PARAKEET_V3_MODEL_ID to 754_288,
        ORUKEET_MODEL_ID to 754_196,
        "nemotron-3-5-streaming-560ms-int8" to 781_988,
    )

    // Streaming models measured too slow for live text on MEMORY_DEVICE, as decode time over audio length. Parakeet
    // Unified took 18.6 to 27.4 s per 2.7 to 4.0 s clip and returned text for one clip of six. See docs/QA.md.
    internal val slowLiveTextFactor: Map<String, Double> = mapOf("parakeet-unified-en-560ms-int8" to 6.9)

    internal fun supportsRoutedParakeetPreparation(id: String?): Boolean =
        id == PARAKEET_V2_MODEL_ID || id == PARAKEET_V3_MODEL_ID

    internal fun supportsRoutedBatchPreparation(id: String?): Boolean =
        id == FASTCONFORMER_CZECH_MODEL_ID || supportsRoutedParakeetPreparation(id)

    internal val formatter = ModelSpec(
        id = "horizon-punctuation-small", name = "Horizon Punctuation + Truecasing Small", family = ModelFamily.HORIZON,
        role = ModelRole.FORMATTER, languages = setOf("cs", "en"), autoLanguage = true, languageIdentification = false,
        streaming = false, minRamBytes = null, manualLanguage = false,
        files = listOf(
            ModelFile(
                "model_quantized.onnx", "$FORMATTER_SOURCE/resolve/$FORMATTER_REVISION/onnx/model_quantized.onnx",
                268_432_863, "a732af171c17413f709d2a37550353cb92d0f07412fc5b7ed0cf7e34efa1ec57",
            ),
            ModelFile(
                "tokenizer.pack", FORMATTER_PACK_URL,
                9_462_731, "c6239906a6dd3da379c0326f84085f7c80a33ca5c161ab5f0149933fd7d8d20a",
            ),
        ),
        license = "Apache-2.0", sourceUrl = "$FORMATTER_SOURCE/tree/$FORMATTER_REVISION",
    )

    // Nemotron and Orukeet with Qwen3 1.7B disrupted dictation on a 5.5 GiB Huawei.
    // Parakeet Unified has a similar weight size. Gemma 4 E2B reached the same process memory as Qwen3 1.7B.
    internal fun allowsLiveCleanup(speech: ModelSpec, cleanup: ModelSpec, totalRamBytes: Long): Boolean =
        cleanup.id != QWEN_17B_MODEL_ID && cleanup.id != GEMMA_E2B_MODEL_ID || totalRamBytes >= LARGE_LIVE_CLEANUP_MIN_RAM ||
            (speech.id != ORUKEET_MODEL_ID && speech.family != ModelFamily.NEMOTRON &&
                speech.family != ModelFamily.PARAKEET_UNIFIED)
    // Whisper tiny/base/small have 99 language tokens; Cantonese belongs to newer large-v3 models.
    val whisperLanguages: Set<String> = (
        "en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no " +
            "th ur hr bg lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw " +
            "gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl " +
            "mg as tt haw ln ha ba jw su"
        ).split(' ').toSet()

    private const val TOKENS_SHA = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"
    private const val TINY_REVISION = "65176e2deb88badc814a94058666cadccc29b61c"
    private const val PARAKEET_SOURCE = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
    private const val PARAKEET_REVISION = "ed5d745623472f97cfc2e6c2916ee248798fc5a8"
    private const val PARAKEET_FILES = "$PARAKEET_SOURCE/resolve/$PARAKEET_REVISION"
    private const val PARAKEET_TOKENS_SHA = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"
    private const val PARAKEET_V2_SOURCE = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8"
    private const val PARAKEET_V2_REVISION = "84b478d541cdbf0c296a7ab5f1e20a6f8f998114"
    private const val PARAKEET_V2_FILES = "$PARAKEET_V2_SOURCE/resolve/$PARAKEET_V2_REVISION"
    private const val NEMOTRON_SOURCE =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11"
    private const val NEMOTRON_REVISION = "ab43d895f5985b1bbab8b6eac8607fcdc05343f3"
    private const val NEMOTRON_FILES = "$NEMOTRON_SOURCE/resolve/$NEMOTRON_REVISION"
    private const val PARAKEET_UNIFIED_SOURCE =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms"
    private const val PARAKEET_UNIFIED_REVISION = "7551fd26fc810cc1e4e043e608db4d13b59be31e"
    private const val PARAKEET_UNIFIED_FILES = "$PARAKEET_UNIFIED_SOURCE/resolve/$PARAKEET_UNIFIED_REVISION"
    private const val MOONSHINE_SOURCE = "https://huggingface.co/csukuangfj2/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27"
    private const val MOONSHINE_REVISION = "d1e6c30921780b8508d04b492dfb3ce8a51605d4"
    private const val MOONSHINE_FILES = "$MOONSHINE_SOURCE/resolve/$MOONSHINE_REVISION"
    // Oruk's standalone copy of the r3 sherpa-onnx INT8 package; hashes match its archive manifest.
    private const val ORUKEET_REVISION = "eac739d754bb171287930e6e63386f5b88f8179e"
    private const val ORUKEET_PATH = "onnx/sherpa-v0.1.0-int8"
    private const val ORUKEET_FILES = "https://huggingface.co/oruk/orukeet/resolve/$ORUKEET_REVISION/$ORUKEET_PATH"
    private val parakeetLanguages: Set<String> =
        "bg hr cs da nl en et fi fr de el hu it lv lt mt pl pt ro sk sl es sv ru uk".split(' ').toSet()
    // NVIDIA's transcription-ready and broad-coverage locales, collapsed to the catalog's language codes.
    private val nemotronLanguages: Set<String> =
        "ar bg cs da de en es et fi fr hi hr hu it ja ko nb nl pl pt ro ru sk sv tr uk vi zh".split(' ').toSet()

    private val iso3ToIso2: Map<String, String> = Locale.getISOLanguages().map(Locale::forLanguageTag)
        .associate { it.isO3Language to it.language }

    // Language/script/dialect IDs from Meta's lang_ids.py at a7fb36017a46eee8953f76bd628c174d51aefeef.
    private val omnilingualVariants: Set<String> = """
        aae_Latn aal_Latn abb_Latn abi_Latn abk_Cyrl abn_Latn abp_Latn abr_Latn abs_Latn aca_Latn
        acd_Latn ace_Latn acf_Latn ach_Latn acm_Arab acn_Latn acr_Latn acu_Latn acw_Arab ade_Latn
        adh_Latn adj_Latn adx_Tibt ady_Cyrl aeb_Arab aec_Arab aeu_Latn afb_Arab afo_Latn afr_Latn
        agd_Latn agg_Latn agn_Latn agr_Latn agu_Latn agx_Cyrl aha_Latn ahk_Latn ahl_Latn ahs_Latn
        aia_Latn ajg_Latn aka_Latn akb_Latn ake_Latn akp_Latn ala_Latn alj_Latn aln_Latn alo_Latn
        alp_Latn als_Latn alt_Cyrl alz_Latn ame_Latn amf_Latn amh_Ethi ami_Latn amk_Latn amu_Latn
        anc_Latn ank_Latn ann_Latn anp_Deva anw_Latn any_Latn aom_Latn aoz_Latn apb_Latn apc_Arab
        apd_Arab apr_Latn arb_Arab arg_Latn arl_Latn arq_Arab ars_Arab ary_Arab arz_Arab asa_Latn
        asg_Latn asm_Beng ast_Latn ata_Latn atb_Latn atg_Latn ati_Latn atq_Latn ava_Cyrl avn_Latn
        avu_Latn awa_Deva awb_Latn awo_Latn ayl_Arab ayo_Latn ayp_Arab ayr_Latn ayz_Latn aze_Arab
        aze_Cyrl aze_Latn azg_Latn azz_Latn bag_Latn bak_Cyrl bam_Latn ban_Latn bao_Latn bas_Latn
        bav_Latn bax_Latn bba_Latn bbb_Latn bbc_Latn bbj_Latn bbl_Geor bbo_Latn bbu_Latn bcc_Arab
        bcc_Latn bce_Latn bci_Latn bcl_Latn bcs_Latn bcw_Latn bcy_Latn bcz_Latn bda_Latn bde_Latn
        bdg_Latn bdh_Latn bdm_Latn bdq_Latn bdu_Latn beb_Latn beh_Latn bel_Cyrl bem_Latn ben_Beng
        bep_Latn bew_Latn bex_Latn bfa_Latn bfd_Latn bfo_Latn bft_Arab bfy_Deva bfz_Deva bgc_Deva
        bgp_Arab bgq_Deva bgr_Latn bgt_Latn bgw_Deva bha_Deva bhb_Deva bhh_Cyrl bho_Deva bhp_Latn
        bht_Deva bhz_Latn bib_Latn bim_Latn bis_Latn biv_Latn bjj_Deva bjk_Latn bjn_Latn bjr_Latn
        bjt_Latn bjv_Latn bjw_Latn bjz_Latn bkd_Latn bkh_Latn bkm_Latn bkv_Latn bky_Latn ble_Latn
        blh_Latn blt_Latn blx_Latn blz_Latn bmm_Latn bmq_Latn bmr_Latn bmu_Latn bmv_Latn bng_Beng
        bnm_Latn bnn_Latn bno_Latn bnp_Latn bns_Deva boa_Latn bod_Tibt boj_Latn bom_Latn bor_Latn
        bos_Latn bou_Latn bov_Latn box_Latn bpr_Latn bps_Latn bqc_Latn bqg_Latn bqi_Arab bqj_Latn
        bqp_Latn bra_Deva bre_Latn brh_Arab bri_Latn bru_Latn brx_Deva bsc_Latn bsh_Arab bsj_Latn
        bsk_Latn bsq_Latn bss_Latn bsy_Latn btd_Latn btm_Latn bts_Latn btt_Latn btv_Arab btx_Latn
        bud_Latn bug_Latn bul_Cyrl bum_Latn buo_Latn bus_Latn bux_Latn bvb_Latn bvc_Latn bvz_Latn
        bwq_Latn bwr_Latn bwu_Latn bxf_Latn bxk_Latn byc_Latn byr_Latn bys_Latn byv_Latn byx_Latn
        bzh_Latn bzi_Thai bzj_Latn bzw_Latn caa_Latn cab_Latn cac_Latn cak_Latn cap_Latn car_Latn
        cas_Latn cat_Latn cax_Latn cbc_Latn cbi_Latn cbr_Latn cbs_Latn cbt_Latn cbu_Latn cbv_Latn
        cce_Latn ccg_Latn cco_Latn cdj_Deva cdo_Hans ceb_Latn ceg_Latn cek_Latn cen_Latn ces_Latn
        cfa_Latn cfm_Latn cgc_Latn cgg_Latn che_Cyrl chf_Latn chq_Latn chv_Cyrl chz_Latn cjk_Latn
        cjo_Latn cjp_Latn cjs_Cyrl ckb_Arab ckl_Latn cko_Latn ckr_Latn ckt_Cyrl cky_Latn cla_Latn
        cle_Latn cly_Latn cme_Latn cmn_Hans cmn_Hant cmo_Khmr cmo_Latn cmr_Latn cnh_Latn cni_Latn
        cnl_Latn cnt_Latn coe_Latn cof_Latn cok_Latn con_Latn cor_Latn cot_Latn cou_Latn cpa_Latn
        cpb_Latn cpu_Latn cpx_Hans cpy_Latn crh_Cyrl crk_Cans crk_Latn crn_Latn crq_Latn crs_Latn
        crt_Latn csk_Latn cso_Latn ctd_Latn cte_Latn ctg_Beng ctl_Latn cto_Latn ctu_Latn cuc_Latn
        cui_Latn cuk_Latn cul_Latn cut_Latn cux_Latn cwa_Latn cwe_Latn cwt_Latn cya_Latn cym_Latn
        daa_Latn dag_Latn dah_Latn dan_Latn dar_Cyrl dav_Latn dbd_Latn dbj_Latn dbq_Latn dcc_Arab
        ddn_Latn ded_Latn deg_Latn des_Latn deu_Latn dga_Latn dgh_Latn dgi_Latn dgk_Latn dgo_Deva
        dgr_Latn dhi_Deva did_Latn dig_Latn dik_Latn dip_Latn div_Thaa dje_Latn djk_Latn dmk_Arab
        dml_Arab dnj_Latn dnt_Latn dnw_Latn dop_Latn dos_Latn dru_Latn dsb_Latn dsh_Latn dtp_Latn
        dts_Latn dty_Deva dua_Latn dug_Latn dwr_Latn dyi_Latn dyo_Latn dyu_Latn dzg_Latn dzo_Tibt
        ebu_Latn ego_Latn eip_Latn eiv_Latn eka_Latn ekk_Latn eko_Latn ekr_Latn ell_Grek ell_Grek_cypr1249
        elm_Latn emp_Latn enb_Latn eng_Latn enx_Latn epo_Latn ese_Latn ess_Latn esu_Latn eto_Latn
        ets_Latn etu_Latn eus_Latn evn_Cyrl ewe_Latn ewo_Latn eyo_Latn eza_Latn fal_Latn fan_Latn
        fao_Latn far_Latn fas_Arab fat_Latn fia_Latn fij_Latn fil_Latn fin_Latn fip_Latn fkk_Latn
        flr_Latn fmp_Latn fmu_Deva fon_Latn fra_Latn frd_Latn fry_Latn fub_Latn fuc_Latn fue_Latn
        ful_Latn fuq_Latn fuv_Latn gag_Cyrl gag_Latn gai_Latn gam_Latn gau_Telu gbi_Latn gbk_Deva
        gbm_Deva gbo_Latn gbr_Latn gby_Latn gcc_Latn gde_Latn gdf_Latn geb_Latn gej_Latn ges_Latn
        ggg_Arab gid_Latn gig_Arab gil_Latn giz_Latn gjk_Arab gjn_Latn gju_Arab gkn_Latn gld_Cyrl
        gle_Latn glg_Latn glk_Arab glv_Latn glw_Latn gmv_Latn gna_Latn gnd_Latn gng_Latn gof_Latn
        gog_Latn gol_Latn gom_Deva gor_Latn gqr_Latn grc_Grek gri_Latn grn_Latn grt_Beng gsl_Latn
        gso_Latn gub_Latn guc_Latn gud_Latn gug_Latn guh_Latn gui_Latn guj_Gujr guk_Ethi gum_Latn
        guo_Latn guq_Latn gur_Latn guu_Latn gux_Latn guz_Latn gvc_Latn gvl_Latn gwc_Arab gwe_Latn
        gwi_Latn gwr_Latn gwt_Arab gym_Latn gyr_Latn gyz_Latn had_Latn hag_Latn hah_Latn hak_Latn
        hao_Latn hap_Latn hat_Latn hau_Latn haw_Latn hay_Latn hbb_Latn hch_Latn heb_Hebr heh_Latn
        her_Latn hia_Latn hif_Latn hig_Latn hil_Latn hin_Deva hkk_Latn hla_Latn hlb_Deva hlt_Latn
        hne_Deva hnn_Latn hno_Arab hns_Latn hoc_Orya hrv_Latn hsb_Latn hto_Latn hub_Latn hue_Latn
        hui_Latn hul_Latn hun_Latn hus_Latn huu_Latn huv_Latn hux_Latn hvn_Latn hwc_Latn hwo_Latn
        hye_Armn hyw_Armn iba_Latn ibb_Latn ibo_Latn icr_Latn ida_Latn idd_Latn idu_Latn ifa_Latn
        ifb_Latn ife_Latn ifk_Latn ifu_Latn ify_Latn igl_Latn ign_Latn ijc_Latn ijn_Latn ikk_Latn
        ikw_Latn ilb_Latn ilo_Latn imo_Latn ina_Latn inb_Latn ind_Latn iou_Latn ipi_Latn ipk_Latn
        iqw_Latn iri_Latn irk_Latn ish_Latn isl_Latn iso_Latn ita_Latn itl_Cyrl its_Latn itv_Latn
        itw_Latn itz_Latn ixl_Latn izr_Latn izz_Latn jac_Latn jal_Latn jam_Latn jav_Latn jax_Latn
        jbu_Latn jen_Latn jic_Latn jiv_Latn jmc_Latn jmd_Latn jmx_Latn jpn_Jpan jqr_Latn juk_Latn
        jun_Orya juo_Latn jvn_Latn kaa_Cyrl kab_Latn kac_Latn kai_Latn kaj_Latn kak_Latn kam_Latn
        kan_Knda kao_Latn kaq_Latn kas_Arab kat_Geor kay_Latn kaz_Cyrl kbd_Cyrl kbl_Latn kbo_Latn
        kbp_Latn kbq_Latn kbr_Latn kbt_Latn kby_Latn kca_Cyrl kcg_Latn kcn_Latn kcq_Latn kdc_Latn
        kde_Latn kdh_Latn kdi_Latn kdj_Latn kdl_Latn kdn_Latn kdt_Khmr kea_Latn kek_Latn ken_Latn
        keo_Latn ker_Latn keu_Latn key_Telu kez_Latn kfb_Deva kff_Telu kfk_Deva kfq_Deva kfr_Gujr
        kfw_Latn kfx_Deva kha_Latn khg_Tibt khk_Cyrl khm_Khmr khq_Latn khw_Arab kia_Latn kij_Latn
        kik_Latn kin_Latn kir_Cyrl kix_Latn kjb_Latn kjc_Latn kje_Latn kjg_Latn kjh_Cyrl kjk_Latn
        kki_Latn kkj_Latn kle_Deva kln_Latn kls_Latn klu_Latn klv_Latn klw_Latn kma_Latn kmd_Latn
        kml_Latn kmr_Arab kmr_Cyrl kmr_Latn kmu_Latn kmy_Latn kna_Latn knb_Latn knc_Latn kne_Latn
        knf_Latn knj_Latn knk_Latn knn_Deva kno_Latn kog_Latn kol_Latn koo_Latn kor_Hang kpo_Latn
        kpq_Latn kps_Latn kpv_Cyrl kpy_Cyrl kpz_Latn kqe_Latn kqo_Latn kqp_Latn kqr_Latn kqy_Ethi
        krc_Cyrl kri_Latn krj_Latn krl_Latn krr_Khmr krs_Latn kru_Deva krx_Latn ksb_Latn ksd_Latn
        ksf_Latn ksr_Latn kss_Latn ksz_Deva ktb_Ethi ktj_Latn kto_Latn kua_Latn kub_Latn kue_Latn
        kuh_Latn kum_Cyrl kur_Arab kus_Latn kvn_Latn kvw_Latn kvx_Arab kwd_Latn kwf_Latn kwi_Latn
        kwm_Latn kxc_Ethi kxf_Latn kxm_Thai kxp_Arab kyb_Latn kyc_Latn kyf_Latn kyg_Latn kyo_Latn
        kyq_Latn kyu_Kali kyx_Latn kyz_Latn kzf_Latn kzi_Latn lac_Latn lag_Latn laj_Latn lam_Latn
        lao_Laoo las_Latn lat_Latn lav_Latn law_Latn lbj_Tibt lbw_Latn lcm_Latn lcp_Thai ldb_Latn
        led_Latn lee_Latn lef_Latn lem_Latn lew_Latn lex_Latn lgg_Latn lgl_Latn lhu_Latn lia_Latn
        lid_Latn lif_Deva lij_Latn lin_Latn lip_Latn lir_Latn lis_Lisu lit_Latn lje_Latn ljp_Latn
        lkb_Latn lke_Latn lla_Latn lld_Latn_gherd lld_Latn_valbadia llg_Latn lln_Latn lme_Latn lnd_Latn lns_Latn
        lnu_Latn loa_Latn lob_Latn lok_Latn lom_Latn lon_Latn loq_Latn lrk_Arab lsi_Latn lsm_Latn
        lss_Arab ltg_Latn lth_Latn lto_Latn ltz_Latn lua_Latn luc_Latn lug_Latn luo_Latn lus_Latn
        lwg_Latn lwo_Latn lww_Latn lzz_Latn maa_Latn mab_Latn mad_Latn maf_Latn mag_Deva mah_Latn
        mai_Deva maj_Latn mak_Latn mal_Mlym mam_Latn maq_Latn mar_Deva mau_Latn maw_Latn max_Latn
        maz_Latn mbb_Latn mbc_Latn mbh_Latn mbj_Latn mbt_Latn mbu_Latn mca_Latn mcb_Latn mcd_Latn
        mcf_Latn mco_Latn mcp_Latn mcq_Latn mcu_Latn mcx_Latn mda_Latn mdd_Latn mdv_Latn mdy_Ethi
        med_Latn mee_Latn meh_Latn mej_Latn mek_Latn mel_Latn men_Latn meq_Latn mer_Latn met_Latn
        meu_Latn mev_Latn mfe_Latn mfh_Latn mfi_Latn mfk_Latn mfm_Latn mfn_Latn mfo_Latn mfq_Latn
        mfv_Latn mfy_Latn mfz_Latn mgd_Latn mge_Latn mgg_Latn mgh_Latn mgi_Latn mgo_Latn mhi_Latn
        mhk_Latn mhr_Cyrl mhu_Latn mhx_Latn mhy_Latn mib_Latn mie_Latn mif_Latn mig_Latn mih_Latn
        mil_Latn mim_Latn min_Latn mio_Latn mip_Latn miq_Latn mit_Latn miu_Latn miy_Latn miz_Latn
        mjl_Deva mjv_Mlym mkd_Cyrl mkf_Latn mki_Arab mkl_Latn mkn_Latn mlg_Latn mlq_Latn mlt_Latn
        mmc_Latn mmg_Latn mnb_Latn mne_Latn mnf_Latn mni_Beng mnk_Latn mnw_Mymr mnx_Latn moa_Latn
        mog_Latn mon_Cyrl mop_Latn mor_Latn mos_Latn mox_Latn moz_Latn mpg_Latn mpm_Latn mpp_Latn
        mpx_Latn mqb_Latn mqf_Latn mqj_Latn mqn_Latn mqy_Latn mri_Latn mrj_Cyrl mrr_Deva mrt_Latn
        mrw_Latn msh_Latn msi_Latn msw_Latn msy_Latn mtd_Latn mtj_Latn mto_Latn mtr_Deva mtu_Latn
        mtx_Latn mua_Latn mug_Latn muh_Latn mui_Latn mup_Deva mur_Latn muv_Mlym muy_Latn mve_Arab
        mvp_Latn mvy_Arab mwq_Latn mwv_Latn mxb_Latn mxq_Latn mxs_Latn mxt_Latn mxu_Latn mxv_Latn
        mxy_Latn mya_Mymr myb_Latn myk_Latn myv_Cyrl myx_Latn myy_Latn mza_Latn mzi_Latn mzj_Latn
        mzk_Latn mzl_Latn mzm_Latn mzw_Latn nab_Latn nag_Latn nal_Latn nan_Latn nap_Latn nas_Latn
        naw_Latn nbh_Latn nca_Latn ncf_Latn nch_Latn ncj_Latn ncl_Latn nco_Latn ncu_Latn ncx_Latn
        ndi_Latn ndj_Latn ndo_Latn ndp_Latn ndv_Latn ndy_Latn ndz_Latn neb_Latn nep_Deva new_Deva
        nfa_Latn nfr_Latn nga_Latn ngi_Latn ngl_Latn ngp_Latn ngu_Latn nhe_Latn nhg_Latn nhi_Latn
        nhn_Latn nhq_Latn nhu_Latn nhw_Latn nhx_Latn nhy_Latn nia_Latn nij_Latn nim_Latn nin_Latn
        nja_Latn nko_Latn nla_Latn nlc_Latn nld_Latn nlg_Latn nlk_Latn nlv_Latn nmg_Latn nmz_Latn
        nnb_Latn nnh_Latn nnq_Latn nnw_Latn noa_Latn nob_Latn nod_Thai noe_Deva nog_Cyrl not_Latn
        npl_Latn npy_Latn nso_Latn nst_Latn nsu_Latn ntm_Latn ntr_Latn nuj_Latn nup_Latn nus_Latn
        nuz_Latn nwb_Latn nxq_Latn nya_Latn nyf_Latn nyn_Latn nyo_Latn nyu_Latn nyy_Latn nzi_Latn
        obo_Latn oci_Latn odk_Arab odu_Latn ogo_Latn ojb_Cans ojb_Latn oku_Latn old_Latn omw_Latn
        onb_Latn ood_Latn orc_Latn orm_Latn oru_Arab ory_Orya oss_Cyrl ote_Latn otq_Latn ozm_Latn
        pab_Latn pad_Latn pag_Latn pam_Latn pan_Guru pao_Latn pap_Latn pau_Latn pbb_Latn pbc_Latn
        pbi_Latn pbs_Latn pbt_Arab pbu_Arab pce_Thai pcm_Latn pex_Latn pez_Latn phl_Arab phr_Arab
        pib_Latn pil_Latn pip_Latn pir_Latn pis_Latn piy_Latn pjt_Latn pkb_Latn pko_Latn plk_Arab
        pls_Latn plt_Latn plw_Latn pmf_Latn pmq_Latn pms_Latn pmy_Latn pnb_Arab pne_Latn pny_Latn
        poc_Latn poe_Latn poh_Latn poi_Latn pol_Latn por_Latn pov_Latn pow_Latn poy_Latn ppk_Latn
        pps_Latn prf_Latn prk_Latn prq_Latn prt_Thai pse_Latn pss_Latn pst_Arab ptu_Latn pua_Latn
        pui_Latn pus_Arab pwg_Latn pwn_Latn pww_Thai pxm_Latn qub_Latn quc_Latn quf_Latn qug_Latn
        quh_Latn qul_Latn qum_Latn qup_Latn qur_Latn qus_Latn quv_Latn quw_Latn qux_Latn quy_Latn
        quz_Latn qva_Latn qvc_Latn qve_Latn qvh_Latn qvi_Latn qvj_Latn qvl_Latn qvm_Latn qvn_Latn
        qvo_Latn qvs_Latn qvw_Latn qvz_Latn qwa_Latn qwh_Latn qws_Latn qxa_Latn qxh_Latn qxl_Latn
        qxn_Latn qxo_Latn qxp_Latn qxr_Latn qxt_Latn qxu_Latn qxw_Latn rag_Latn rah_Beng rai_Latn
        rap_Latn rav_Deva raw_Latn rej_Latn rel_Latn rgu_Latn rhg_Latn rif_Arab rif_Latn rim_Latn
        rjs_Deva rkt_Beng rmc_Cyrl rmc_Latn rmo_Latn rmy_Cyrl rmy_Latn rng_Latn rnl_Latn rob_Latn
        rof_Latn roh_Latn_surs1244 rol_Latn ron_Latn roo_Latn rop_Latn rro_Latn rth_Latn rub_Latn ruc_Latn
        ruf_Latn rug_Latn run_Latn rus_Cyrl rwm_Latn rwr_Deva sab_Latn sag_Latn sah_Cyrl saj_Latn
        saq_Latn sas_Latn sau_Latn say_Latn sba_Latn sbd_Latn sbl_Latn sbn_Arab sbp_Latn sch_Latn
        sck_Deva scl_Arab scn_Latn sco_Latn sda_Latn sdo_Latn sea_Latn seh_Latn sei_Latn ses_Latn
        sey_Latn sgb_Latn sgj_Deva sgw_Ethi shi_Latn shk_Latn shn_Mymr sho_Latn shp_Latn sid_Latn
        sig_Latn sil_Latn sin_Sinh sip_Tibt siw_Latn sja_Latn sjm_Latn sjp_Deva sjr_Latn skg_Latn
        skr_Arab sld_Latn slk_Latn slu_Latn slv_Latn sml_Latn smo_Latn sna_Latn snc_Latn snd_Arab
        sne_Latn snk_Latn snn_Latn snp_Latn snv_Latn snw_Latn sol_Latn som_Latn soy_Latn spa_Latn
        spp_Latn sps_Latn spy_Latn src_Latn srd_Latn sri_Latn srm_Latn srn_Latn sro_Latn srp_Cyrl
        srr_Latn srx_Deva ssi_Arab ste_Latn stn_Latn stp_Latn sua_Latn suc_Latn suk_Latn sun_Latn
        sur_Latn sus_Latn suv_Latn suz_Deva sva_Geor swe_Latn swh_Latn swv_Deva sxb_Latn sxn_Latn
        sya_Latn syl_Latn sza_Latn szy_Latn tac_Latn taj_Deva tam_Taml tan_Latn tao_Latn tap_Latn
        taq_Latn tar_Latn tat_Cyrl tav_Latn tay_Latn tbc_Latn tbf_Latn tbg_Latn tbk_Latn tbl_Latn
        tby_Latn tbz_Latn tca_Latn tcc_Latn tcf_Latn tcy_Mlym tcz_Latn tdj_Latn tdn_Latn tdx_Latn
        ted_Latn tee_Latn tel_Telu tem_Latn teo_Latn ter_Latn tew_Latn tex_Latn tfr_Latn tgc_Latn
        tgj_Latn tgk_Cyrl tgl_Latn tgo_Latn tgp_Latn tha_Thai the_Deva thk_Latn thl_Deva thq_Deva
        thr_Deva thv_Tfng tig_Ethi tih_Latn tik_Latn tio_Latn tir_Ethi tkg_Latn tkr_Latn tkt_Deva
        tlb_Latn tli_Latn tlj_Latn tlp_Latn tly_Latn tmc_Latn tmf_Latn tna_Latn tng_Latn tnk_Latn
        tnn_Latn tnp_Latn tnr_Latn tnt_Latn tob_Latn toc_Latn toh_Latn tok_Latn tom_Latn top_Latn
        tos_Latn tpi_Latn tpl_Latn tpm_Latn tpp_Latn tpt_Latn tpz_Latn tqp_Latn trc_Latn tri_Latn
        trn_Latn trp_Latn trq_Latn trs_Latn trv_Latn trw_Arab tsn_Latn tso_Latn tsz_Latn ttc_Latn
        tte_Latn ttj_Latn ttq_Tfng ttr_Latn ttu_Latn tue_Latn tuf_Latn tui_Latn tuk_Arab tuk_Latn
        tul_Latn tuo_Latn tuq_Latn tur_Latn tuv_Latn tuy_Latn tvo_Latn tvu_Latn tvw_Latn twb_Latn
        twe_Latn twu_Latn txa_Latn txq_Latn txs_Latn txu_Latn txy_Latn tye_Latn tzh_Latn tzj_Latn
        tzo_Latn ubl_Latn ubu_Latn udl_Latn udm_Cyrl udu_Latn uig_Arab uig_Cyrl uki_Orya ukr_Cyrl
        ukv_Latn umb_Latn upv_Latn ura_Latn urb_Latn urd_Arab urd_Deva urd_Latn urh_Latn urk_Thai
        urt_Latn ury_Latn ush_Arab usp_Latn uzb_Cyrl uzb_Latn uzn_Latn vag_Latn vah_Deva vai_Latn
        var_Latn ver_Latn vid_Latn vie_Latn vif_Latn vmc_Latn vmj_Latn vmm_Latn vmp_Latn vmw_Latn
        vmy_Latn vmz_Latn vro_Latn vun_Latn vut_Latn wal_Ethi wal_Latn wap_Latn war_Latn waw_Latn
        way_Latn wba_Latn wbl_Latn wbr_Deva wci_Latn weo_Latn wes_Latn wja_Latn wji_Latn wlo_Latn
        wlx_Latn wmw_Latn wob_Latn wof_Latn wol_Latn wsg_Telu wwa_Latn xal_Cyrl xdy_Latn xed_Latn
        xer_Latn xhe_Arab xho_Latn xka_Arab xkl_Latn xmf_Geor xmm_Latn xmv_Latn xnj_Latn xnr_Deva
        xog_Latn xon_Latn xpe_Latn xrb_Latn xsb_Latn xsm_Latn xsr_Deva xsu_Latn xta_Latn xtd_Latn
        xte_Latn xti_Latn xtm_Latn xtn_Latn xtu_Latn xua_Taml xuo_Latn yaa_Latn yad_Latn yal_Latn
        yam_Latn yao_Latn yaq_Latn yas_Latn yat_Latn yav_Latn yay_Latn yaz_Latn yba_Latn ybb_Latn
        ycl_Latn ycn_Latn ydd_Hebr ydg_Arab yea_Mlym yer_Latn yes_Latn yka_Latn yli_Latn yor_Latn
        yre_Latn yua_Latn yue_Hans yue_Hant yuz_Latn yva_Latn zaa_Latn zab_Latn zac_Latn zad_Latn
        zae_Latn zai_Latn zam_Latn zao_Latn zaq_Latn zar_Latn zas_Latn zav_Latn zaw_Latn zca_Latn
        zga_Latn zim_Latn ziw_Latn zmz_Latn zne_Latn zoc_Latn zoh_Latn zor_Latn zos_Latn zpc_Latn
        zpg_Latn zpi_Latn zpl_Latn zpm_Latn zpo_Latn zpt_Latn zpu_Latn zpv_Latn zpy_Latn zpz_Latn
        zsm_Latn ztg_Latn ztn_Latn ztp_Latn ztq_Latn zts_Latn ztu_Latn zty_Latn zul_Latn zyb_Latn
        zyp_Latn zza_Latn
        """.trimIndent().split(Regex("\\s+")).map { identifier ->
            val parts = identifier.split('_')
            val base = iso3ToIso2[parts[0]] ?: parts[0]
            base + "-" + parts[1] + if (parts.size > 2) "-x-" + parts.drop(2).joinToString("-") else ""
        }.toSet()
    private val omnilingualLanguages: Set<String> = omnilingualVariants.map { it.substringBefore('-') }.toSet()


    private val whisperTiny = whisper(
        "tiny", TINY_REVISION,
        12_937_772, "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434",
        89_855_401, "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925",
    )
    private val whisperBase = whisper(
        "base", "bb53ee204431c90d314c1cc08d28d23e5b7927cc",
        29_120_534, "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
        130_672_026, "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
        benchmarks = listOf(huaweiFleurs("cs", 82.63, 11.78), huaweiFleurs("en", 8.85, 7.17)),
    )
    private val whisperSmall = whisper(
        "small", "8f3c18b358db4d1f2fc1eae49d75cd20989e4309",
        112_442_483, "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
        262_226_114, "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
    )

    val models: List<ModelSpec> = listOf(
        formatter,
        whisperTiny,
        whisperBase,
        whisperSmall,
        ModelSpec(
            id = "zipformer-en-streaming", name = "Zipformer English", family = ModelFamily.ZIPFORMER,
            role = ModelRole.ASR, languages = setOf("en"), autoLanguage = false,
            languageIdentification = false, streaming = true, minRamBytes = null,
            files = listOf(
                zipformerFile("encoder", 71_082_637, "0d072fd4ef956294ba9db9e9a71a541ac70659095ec4934c8453d8b2fe740187"),
                zipformerFile("decoder", 1_307_236, "98da299f471e38bb4e1a8df579b8cc9122d6039576a77e357b3c60f17dd83b02"),
                zipformerFile("joiner", 259_335, "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297"),
                ModelFile(
                    "tokens.txt", zipformerUrl("tokens.txt"), 5_048,
                    "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb",
                ),
            ),
            license = "Apache-2.0",
            sourceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26",
            benchmarks = listOf(huaweiFleurs("en", 31.92, 3.33)),
        ),
        ModelSpec(
            id = "parakeet-unified-en-560ms-int8", name = "Parakeet Unified English",
            family = ModelFamily.PARAKEET_UNIFIED, role = ModelRole.ASR, languages = setOf("en"),
            autoLanguage = false, languageIdentification = false, streaming = true, minRamBytes = null,
            files = listOf(
                transducerFile(PARAKEET_UNIFIED_FILES, "encoder", 654_046_389, "e566c3f014598a41724f2df028779a2d4cf7943cbefa324964f6a72e8ee255fb"),
                transducerFile(PARAKEET_UNIFIED_FILES, "decoder", 7_257_777, "34fea72425d2506600772ba191a6d3f99c0710abdb68d9a3dc89fa8cb2aa473a"),
                transducerFile(PARAKEET_UNIFIED_FILES, "joiner", 1_735_860, "869f43f7d24595c55581ad3bf249a935fb8a71389fbdaa7504b9f46f93140f8a"),
                ModelFile("tokens.txt", "$PARAKEET_UNIFIED_FILES/tokens.txt", 8_952,
                    "dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff"),
            ),
            license = "NVIDIA Open Model License", sourceUrl = "$PARAKEET_UNIFIED_SOURCE/tree/$PARAKEET_UNIFIED_REVISION",
        ),
        ModelSpec(
            id = "moonshine-tiny-en-quantized", name = "Moonshine Tiny English",
            family = ModelFamily.MOONSHINE, role = ModelRole.ASR, languages = setOf("en"),
            autoLanguage = false, languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile("encoder_model.ort", "$MOONSHINE_FILES/encoder_model.ort", 13_281_600,
                    "94e90a4654fc45cdfedb77c4c08e1739f48862998e58fada384b25118134f221"),
                ModelFile("decoder_model_merged.ort", "$MOONSHINE_FILES/decoder_model_merged.ort", 30_412_256,
                    "cf524c4862d36e9e5ab032eddc73637efd822d70e868ac575cf1a46e1e4708a0"),
                ModelFile("tokens.txt", "$MOONSHINE_FILES/tokens.txt", 549_350,
                    "2870d843e14c1e187bf1913a521562a63b53933814bd7f2145120468f494a049"),
                ModelFile("license.txt", "$MOONSHINE_FILES/LICENSE", 13_344,
                    "6148d7574a6554b7379b633cfd4c4fe5840c3f548d13bc83e00b52dc6fa00abd"),
            ),
            license = "MIT", sourceUrl = "$MOONSHINE_SOURCE/tree/$MOONSHINE_REVISION",
        ),
        // Cache-aware NeMo transducer with per-stream language prompts.
        // Native output is cased and punctuated, and sherpa-onnx strips the auto-detected language tag.
        ModelSpec(
            id = "nemotron-3-5-streaming-560ms-int8", name = "Nemotron 3.5 Streaming",
            family = ModelFamily.NEMOTRON, role = ModelRole.ASR, languages = nemotronLanguages,
            autoLanguage = true, languageIdentification = false, streaming = true, minRamBytes = null,
            files = listOf(
                transducerFile(NEMOTRON_FILES, "encoder", 657_601_403, "012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68"),
                transducerFile(NEMOTRON_FILES, "decoder", 14_978_075, "19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0"),
                transducerFile(NEMOTRON_FILES, "joiner", 9_504_438, "4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce"),
                ModelFile(
                    "tokens.txt", "$NEMOTRON_FILES/tokens.txt", 131_440,
                    "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a",
                ),
            ),
            license = "OpenMDW-1.1", sourceUrl = "$NEMOTRON_SOURCE/tree/$NEMOTRON_REVISION",
            benchmarks = listOf(huaweiFleurs("cs", 33.16, 14.92), huaweiFleurs("en", 14.23, 14.74)),
        ),
        ModelSpec(
            id = PARAKEET_V3_MODEL_ID, name = "Parakeet TDT 0.6B v3", family = ModelFamily.PARAKEET,
            role = ModelRole.ASR,
            languages = parakeetLanguages,
            autoLanguage = true, languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                transducerFile(PARAKEET_FILES, "encoder", 652_282_294, "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479"),
                transducerFile(PARAKEET_FILES, "decoder", 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
                transducerFile(PARAKEET_FILES, "joiner", 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
                ModelFile("tokens.txt", "$PARAKEET_FILES/tokens.txt", 93_939, PARAKEET_TOKENS_SHA),
            ),
            license = "CC-BY-4.0", sourceUrl = "$PARAKEET_SOURCE/tree/$PARAKEET_REVISION",
            benchmarks = listOf(huaweiFleurs("cs", 26.84, 5.87), huaweiFleurs("en", 11.92, 5.87)) +
                listOf("en" to 11.16, "de" to 6.84, "fr" to 8.69, "es" to 4.55).map { (language, error) ->
                    ModelBenchmark(
                        language, "WER", error, "FLEURS test (300 clips per language)",
                        "sherpa-onnx project evaluation, ignoring punctuation and case",
                        "$PARAKEET_SOURCE/blob/$PARAKEET_REVISION/README.md#evaluation",
                    )
                },
            manualLanguage = false,
        ),
        // English-only TDT; its README scores the same 300 FLEURS clips with the harness behind v3's results.
        ModelSpec(
            id = PARAKEET_V2_MODEL_ID, name = "Parakeet TDT 0.6B v2", family = ModelFamily.PARAKEET,
            role = ModelRole.ASR, languages = setOf("en"),
            autoLanguage = false, languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                transducerFile(PARAKEET_V2_FILES, "encoder", 652_282_309, "92a10bd9c23936ea0566c29f963bc57c2a5df4261b6a8921c39abea66557ca8b"),
                transducerFile(PARAKEET_V2_FILES, "decoder", 7_257_753, "4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41"),
                transducerFile(PARAKEET_V2_FILES, "joiner", 1_739_080, "77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428"),
                ModelFile(
                    "tokens.txt", "$PARAKEET_V2_FILES/tokens.txt", 9_384,
                    "ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d",
                ),
            ),
            license = "CC-BY-4.0", sourceUrl = "$PARAKEET_V2_SOURCE/tree/$PARAKEET_V2_REVISION",
            benchmarks = listOf(
                huaweiFleurs("en", 4.62, 5.82),
                ModelBenchmark(
                    "en", "WER", 6.48, "FLEURS test (300 clips per language)",
                    "sherpa-onnx project evaluation, ignoring punctuation and case",
                    "$PARAKEET_V2_SOURCE/blob/$PARAKEET_V2_REVISION/README.md#evaluation",
                ),
            ),
        ),
        // Orukeet r3 keeps the Parakeet TDT v3 graph interface and byte-identical tokens.
        ModelSpec(
            id = ORUKEET_MODEL_ID, name = "Orukeet v0.1.0", family = ModelFamily.PARAKEET,
            role = ModelRole.ASR, languages = parakeetLanguages,
            autoLanguage = true, languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                transducerFile(ORUKEET_FILES, "encoder", 653_182_378, "7b55f2a504a20a8e462899f5befd45f4a1784948d76ed0127902d9cf39405487"),
                transducerFile(ORUKEET_FILES, "decoder", 11_845_332, "c185c2afb4c77c94bb1314807ecb3dc1623057a3dc540b83e10301af9bf4cfca"),
                transducerFile(ORUKEET_FILES, "joiner", 6_355_335, "1a7e90abf7172d926dd7e2edac2a5d5035c24dfb641a15e131d57b6a5f63cdd3"),
                ModelFile("tokens.txt", "$ORUKEET_FILES/tokens.txt", 93_939, PARAKEET_TOKENS_SHA),
            ),
            license = "CC-BY-SA-4.0",
            sourceUrl = "https://huggingface.co/oruk/orukeet/tree/$ORUKEET_REVISION/$ORUKEET_PATH",
            benchmarks = listOf(
                huaweiFleurs("cs", 20.53, 3.08, decodesPerClip = 2),
                huaweiFleurs("en", 15.00, 3.01, decodesPerClip = 2),
                ModelBenchmark(
                    "en", "WER", 11.40, "640 English clips from 10 corpora (orukeet-app-eval-v1)",
                    "Oruk evaluation through OpenWhispr's sherpa-onnx CPU path with 15-second segments and " +
                        "the Whisper English normalizer. This optimized encoder's 640 transcripts match the scored export.",
                    "https://github.com/Oruk-AI/orukeet/blob/0c492b173a6a4fc14360ccb11f506d130ba646f7/integrations/openwhispr/APP_BENCHMARKS.md#recognition",
                ),
            ),
            manualLanguage = false,
        ),
        ModelSpec(
            id = FASTCONFORMER_CZECH_MODEL_ID, name = "FastConformer Czech", family = ModelFamily.NEMO_CTC,
            role = ModelRole.ASR, languages = setOf("cs"), autoLanguage = false, languageIdentification = false,
            streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile("model.onnx", FASTCONFORMER_MODEL_URL, 21_056_971,
                    "f6abe3ba09694a880d6596f61e6b9ef9424593b9a924603b6a5c616ee2c42cc3"),
                ModelFile("tokens.txt", FASTCONFORMER_TOKENS_URL, 4_662,
                    "cbe5c98a0f883e9f381311fcd3c024571f9185b761413330bb4fd99db0ee4bbd"),
            ),
            license = "CC-BY-4.0",
            sourceUrl = "https://huggingface.co/comodoro/stt_cs_fastconformer_ctc_small/tree/48972df9209ab874a6d885cf4845f6c2c8c07dae",
        ),
        ModelSpec(
            id = "omnilingual-300m-int8", name = "Omnilingual ASR 300M", family = ModelFamily.OMNILINGUAL,
            role = ModelRole.ASR, languages = omnilingualLanguages, autoLanguage = true,
            languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile(
                    "model.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12/resolve/6abf1ece20cd2308bdb7d13cd78ec1c44fa4c094/model.int8.onnx",
                    365_352_120, "e7c4e54ee4c4c47829cc6667d5d00ed8ea7bef1dcfeef0fce766f77752a2726c",
                ),
                ModelFile(
                    "tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12/resolve/6abf1ece20cd2308bdb7d13cd78ec1c44fa4c094/tokens.txt",
                    86_423, "a7a044c52cb29cbe8b0dc1953e92cefd4ca16b0ed968177b6beab21f9a7d0b31",
                ),
            ),
            license = "Apache-2.0",
            sourceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12",
            manualLanguage = false, languageVariants = omnilingualVariants,
        ),
        languageDetector(whisperTiny),
        languageDetector(whisperBase),
        languageDetector(whisperSmall),
        ModelSpec(
            id = VOXLINGUA_MODEL_ID, name = "VoxLingua107 language detector", family = ModelFamily.VOXLINGUA,
            role = ModelRole.LANGUAGE_DETECTOR, autoLanguage = true, languageIdentification = true,
            streaming = false, minRamBytes = null, manualLanguage = false,
            // The pinned label file spells Hebrew as iw. The app uses he.
            languages = ("ab af am ar as az ba be bg bn bo br bs ca ceb cs cy da de el en eo es et eu fa fi fo fr " +
                "gl gn gu gv ha haw he hi hr ht hu hy ia id is it ja jw ka kk km kn ko la lb ln lo lt lv mg mi " +
                "mk ml mn mr ms mt my ne nl nn no oc pa pl ps pt ro ru sa sco sd si sk sl sn so sq sr su sv " +
                "sw ta te tg th tk tl tr tt uk ur uz vi war yi yo zh").split(' ').toSet(),
            files = listOf(
                ModelFile(
                    "model.onnx", "$VOXLINGUA_SOURCE/resolve/$VOXLINGUA_REVISION/lid-ecapa-voxlingua107.int8.onnx",
                    26_602_386, "3f1504000353f1da5015ae0df0bdae8d1fd7064680e45a8c9cb02740d78c4fa9",
                ),
                ModelFile(
                    "labels.txt", "$VOXLINGUA_SOURCE/resolve/$VOXLINGUA_REVISION/lid-labels.txt",
                    432, "8be3791b6a1dfe2db769f32e93d6e7571a42662f3336a33ad837409745d5af04",
                ),
            ),
            license = "Apache-2.0", sourceUrl = "$VOXLINGUA_SOURCE/tree/$VOXLINGUA_REVISION",
        ),
        ModelSpec(
            id = "qwen3-06b-editing", name = "Qwen3 0.6B local editing", family = ModelFamily.QWEN,
            role = ModelRole.SEMANTIC, languages = emptySet(), autoLanguage = false,
            languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile(
                    "model.litertlm",
                    "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/8768ea43e6d801ee0d353e5036007e6790a2ba05/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                    343_490_560, "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
                ),
            ),
            license = "Apache-2.0", sourceUrl = "https://huggingface.co/litert-community/Qwen3-0.6B",
        ),
        ModelSpec(
            id = QWEN_17B_MODEL_ID, name = "Qwen3 1.7B local editing", family = ModelFamily.QWEN,
            role = ModelRole.SEMANTIC, languages = emptySet(), autoLanguage = false,
            languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile(
                    "model.litertlm",
                    "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/c421cc3775575372ac2ca4aa1bebc97300ae36b6/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
                    977_184_032, "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
                ),
            ),
            license = "Apache-2.0", sourceUrl = "https://huggingface.co/litert-community/Qwen3-1.7B",
        ),
        ModelSpec(
            id = GEMMA_E2B_MODEL_ID, name = "Gemma 4 E2B local editing", family = ModelFamily.GEMMA,
            role = ModelRole.SEMANTIC, languages = emptySet(), autoLanguage = false,
            languageIdentification = false, streaming = false, minRamBytes = null,
            files = listOf(
                ModelFile(
                    "model.litertlm", "$GEMMA_SOURCE/resolve/$GEMMA_REVISION/gemma-4-E2B-it.litertlm",
                    2_588_147_712, "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
                ),
            ),
            license = "Apache-2.0", sourceUrl = "$GEMMA_SOURCE/tree/$GEMMA_REVISION",
        ),
    )

    val asrModels: List<ModelSpec> = models.filter { it.role == ModelRole.ASR }
    val detectors: List<ModelSpec> = models.filter { it.role == ModelRole.LANGUAGE_DETECTOR }
    val semanticModels: List<ModelSpec> = models.filter { it.role == ModelRole.SEMANTIC }
    val languages: Set<String> = asrModels.flatMap { it.languages }.toSet()

    fun byId(id: String?): ModelSpec? = models.firstOrNull { it.id == id }

    private fun huaweiFleurs(language: String, errorRate: Double, decodeSeconds: Double, decodesPerClip: Int = 1) =
        ModelBenchmark(
            language, "WER", errorRate, "FLEURS test sample (12 clips per language)",
            "Selia Speak on Huawei YAL-L21, Android 10. Whole audio files decoded with a language hint when supported. " +
                "Timing uses total decode time divided by total audio duration. Male speakers only. " +
                "References and output use NFC and lowercase. The scorer compares letters, marks and digits.",
            "https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data",
            decodeSpeed = ModelDecodeSpeed(decodeSeconds, "Huawei YAL-L21", decodesPerClip),
            sourceIsDataset = true,
            usesAudioFiles = true,
        )

    private fun whisper(
        size: String, revision: String, encoderBytes: Long, encoderSha: String, decoderBytes: Long, decoderSha: String,
        benchmarks: List<ModelBenchmark> = emptyList(),
    ) = ModelSpec(
        id = "whisper-$size-int8", name = "Whisper ${size.replaceFirstChar(Char::uppercase)}",
        family = ModelFamily.WHISPER, role = ModelRole.ASR, languages = whisperLanguages,
        autoLanguage = true, languageIdentification = false, streaming = false, minRamBytes = null,
        files = listOf(
            whisperFile(size, revision, "encoder", encoderBytes, encoderSha),
            whisperFile(size, revision, "decoder", decoderBytes, decoderSha),
            whisperTokens(size, revision),
        ),
        license = "MIT", sourceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$size",
        benchmarks = benchmarks,
    )

    private fun languageDetector(whisper: ModelSpec) = whisper.copy(
        id = "${whisper.id.removeSuffix("-int8")}-lid",
        name = "${whisper.name} language detector",
        role = ModelRole.LANGUAGE_DETECTOR,
        languageIdentification = true,
        sourceUrl = "https://k2-fsa.github.io/sherpa/onnx/spoken-language-identification/pretrained_models.html",
        benchmarks = emptyList(),
    )

    private fun whisperFile(size: String, revision: String, part: String, bytes: Long, sha: String) = ModelFile(
        "$part.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$size/resolve/$revision/$size-$part.int8.onnx",
        bytes, sha,
    )

    private fun whisperTokens(size: String, revision: String) = ModelFile(
        "tokens.txt", "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$size/resolve/$revision/$size-tokens.txt",
        816_730, TOKENS_SHA,
    )

    private fun zipformerFile(part: String, bytes: Long, sha: String) = ModelFile(
        "$part.onnx", zipformerUrl("$part-epoch-99-avg-1-chunk-16-left-64.int8.onnx"), bytes, sha,
    )

    private fun transducerFile(base: String, part: String, bytes: Long, sha: String) =
        ModelFile("$part.onnx", "$base/$part.int8.onnx", bytes, sha)

    private fun zipformerUrl(filename: String) =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/$filename"
}
