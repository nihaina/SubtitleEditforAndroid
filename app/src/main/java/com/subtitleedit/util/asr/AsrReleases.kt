package com.subtitleedit.util.asr

/** Pinned public release manifests, including all ONNX external weight files. */
internal object AsrReleases {
    const val QWEN_ASR = "https://github.com/nihaina/Qwen3-ASR-ONNX/releases/tag/v1.0.0"
    const val PARAKEET = "https://github.com/nihaina/Parakeet-ONNX/releases/tag/v1.0.0"
    const val HAAS = "https://github.com/nihaina/Haas-ja-v1.0-ONNX/releases/tag/v1.0.0"
    const val SENSE = "https://github.com/nihaina/SenseVoiceSmall-ONNX/releases/tag/v1.0.0"
    const val SENSE_NPU = "https://github.com/nihaina/SenseVoiceSmall-ONNX/releases/tag/qnn-v1.0.0"

    val sv = AsrBundle(
        "SenseVoiceSmall-ONNX-INT8-v1.0.0", SENSE, 160622792L,
        "1fcbf9367dcb3ff2ac93ba3f1473158d4de5c344468c6dcb459defecc1ae8f38",
        listOf(
            AsrFile("model.int8.onnx", 237118791L, "b406b5aa15c39ca7f690657d0fcbdd233748551d832e482ad8cd0ea627600a70"),
            AsrFile("tokens.txt", 315894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            AsrFile("am.mvn", 11203L, "29b3c740a2c0cfc6b308126d31d7f265fa2be74f3bb095cd2f143ea970896ae5"),
            AsrFile("chn_jpn_yue_eng_ko_spectok.bpe.model", 377341L, "aa87f86064c3730d799ddf7af3c04659151102cba548bce325cf06ba4da4e6a8"),
            AsrFile("config.yaml", 1855L, "f71e239ba36705564b5bf2d2ffd07eece07b8e3f2bbf6d2c99d8df856339ac19"),
            AsrFile("MODEL_LICENSE.md", 9525L, "43e61671aac902b3b60ca4f86f66c0e2b682f1326140ff3a7a7f602b184d8f91"),
            AsrFile("NOTICE.txt", 633L, "e842cdd8c09b69be30a72a2ab7a9d650021e5ef3ba8d4b43fb77a99769a98935"),
            AsrFile("SHA256SUMS.txt", 573L, "d163dc71367569da161608d54e6f7b860a80184891206193154a64f930d4a386"),
        ),
    )

    val sv5 = AsrBundle(
        "SenseVoiceSmall-QNN-5s-int8-v1.0.0", SENSE_NPU, 240554003L,
        "ca545527bd7889f66c188ec291420f3f928e85a0779e80d9c23167e5e6519d79",
        listOf(
            AsrFile("frontend.bin", 40320L, "23acf4c6584c9bdc5b76177573a4989c3de0e0ce408bc147cd69423d11e6e473"),
            AsrFile("libsensevoice_5s_int8.so", 255737088L, "10400b44ee42ed66db6daaffb9e75539ed0d33cb7a48bf9bfd2e02b1ef410d4f"),
            AsrFile("MODEL_LICENSE.md", 9525L, "43e61671aac902b3b60ca4f86f66c0e2b682f1326140ff3a7a7f602b184d8f91"),
            AsrFile("NOTICE.txt", 386L, "d146465954e08151a1f4e8e9aea26c15b1b062fd917b8af4770dad5401080978"),
            AsrFile("tokens.txt", 315894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            AsrFile("SHA256SUMS.txt", 407L, "1ffe0d935f15e2f3b5647e4d1b62c9c4a083be8677625e708b8499c8ba11202e"),
        ),
    )

    val sv8 = AsrBundle(
        "SenseVoiceSmall-QNN-8s-int8-v1.0.0", SENSE_NPU, 240655505L,
        "735d85ff3bd3c094f6d16dacbe9e89612faaec2cc28017dbbdb6f2afaabed137",
        listOf(
            AsrFile("frontend.bin", 40320L, "23acf4c6584c9bdc5b76177573a4989c3de0e0ce408bc147cd69423d11e6e473"),
            AsrFile("libsensevoice_8s_int8.so", 255849088L, "1055959524b0f0aa53a1dde05d8651ebe3a356e717e3b38df222bf7e98a7acca"),
            AsrFile("MODEL_LICENSE.md", 9525L, "43e61671aac902b3b60ca4f86f66c0e2b682f1326140ff3a7a7f602b184d8f91"),
            AsrFile("NOTICE.txt", 386L, "d146465954e08151a1f4e8e9aea26c15b1b062fd917b8af4770dad5401080978"),
            AsrFile("tokens.txt", 315894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            AsrFile("SHA256SUMS.txt", 407L, "376f836a0c316385b3d215b5872efcd90646f2ff6d100077be86b58b507c0a09"),
        ),
    )

    val sv10 = AsrBundle(
        "SenseVoiceSmall-QNN-10s-int8-v1.0.0", SENSE_NPU, 240724891L,
        "b89f4d927170ceef5863b8b74ef66e1ac0677a9a69b09260ad29435af77a2849",
        listOf(
            AsrFile("frontend.bin", 40320L, "23acf4c6584c9bdc5b76177573a4989c3de0e0ce408bc147cd69423d11e6e473"),
            AsrFile("libsensevoice_10s_int8.so", 255925248L, "0d364ec69d5620ad131ae0dc938a2c3587ab908cf2a1205b74dbe0e97f847eb0"),
            AsrFile("MODEL_LICENSE.md", 9525L, "43e61671aac902b3b60ca4f86f66c0e2b682f1326140ff3a7a7f602b184d8f91"),
            AsrFile("NOTICE.txt", 386L, "d146465954e08151a1f4e8e9aea26c15b1b062fd917b8af4770dad5401080978"),
            AsrFile("tokens.txt", 315894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            AsrFile("SHA256SUMS.txt", 408L, "e8d1e2af1d6bf6cd15a4e60ab20a7531a0fa828bde8f01ad6ba0ba5a5ef0e2c7"),
        ),
    )

    val ja = AsrBundle(
        "parakeet-tdt_ctc-0.6b-ja-int8-v1.0.0", PARAKEET, 584816442L,
        "3f6fdb0571b3cd804144dcd56a4fc2856a658055f155954e4adf85f0b8bd9c49",
        listOf(
            AsrFile("decoder.int8.onnx", 29883119L, "65304fe5991cd1e37a0749d10e781cb8bea15a176258342872175676d120bdf5"),
            AsrFile("encoder.int8.onnx", 6305128L, "e07466044a249ced4667e17a8d6a9abe0b6a9ddc7d88de0b0a7359cda227f863"),
            AsrFile("encoder.int8.onnx.data", 613798336L, "57e450165dd0106043cb9fda49d0f9a59e25779993e7993ea0e930e6e7b8e263"),
            AsrFile("joiner.int8.onnx", 1995109L, "adcf8fa5de2f332bd68082b961d87a7a1546cf9c6076ea8d9bf2dd11a528ea12"),
            AsrFile("NOTICE.txt", 363L, "c8c6367eacdf48a4d3614864e569164a6c333a2cc68b0e86443e122146d74df8"),
            AsrFile("tokens.txt", 28557L, "732f64c53909f2620c713f4106b487d92e6f54a6915b3cd3d1dbd32f9f4f392a"),
            AsrFile("SHA256SUMS.txt", 494L, "58d4ee2bae478dff913df69c16938d4fe78d157f76eb12f1346ff29d6c232a22"),
        ),
        previousPackaging = AsrPackaging(
            584816444L, "f066325ce8e7ad63ed8c0f095453006a19342838fd3cefa2c80e4f76d66dd7d2",
            AsrFile("NOTICE.txt", 358L, "3c16937b57dc036957b5fc09e4d0d1959c94d8f9ba25720be4b7e4553e6ec20a"),
            AsrFile("SHA256SUMS.txt", 494L, "81595a6ef19d251b4f7982810fb02664c5d34e12e07077d68c7190e561a5af5e"),
        ),
    )

    val v3 = AsrBundle(
        "parakeet-tdt-0.6b-v3-int8-v1.0.0", PARAKEET, 584854825L,
        "8c4f2c7230925e470facd85f491d653a93007183f109bf3d623bf16bae1aeda3",
        listOf(
            AsrFile("decoder.int8.onnx", 33180403L, "810dfb3810458d222e53e38395cbc5a4cda430e4ee0742544600844b6d63bf3a"),
            AsrFile("encoder.int8.onnx", 4477201L, "a074312d3f18cd1f07101b7e81355091cca646a78ff1a873c2cbe88eb7aa498c"),
            AsrFile("encoder.int8.onnx.data", 612273792L, "50f1af9573e4685a6fa19806dbe4ce072bb50be43d99128cc7be6f7949427411"),
            AsrFile("joiner.int8.onnx", 5312876L, "a42347bdc2d3b96c20b55610d0bf1e0c6260573b19fb58f9129f3d550a1376cb"),
            AsrFile("NOTICE.txt", 367L, "e69252521501f9281a4a179464f6c68627ba9e7b32d9f7be26cf9c81d307d189"),
            AsrFile("tokens.txt", 93939L, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
            AsrFile("SHA256SUMS.txt", 494L, "f311a2828b9dc7ce2dff92dd07db3c23a1efc626caf5e48e1b710ea860f07e39"),
        ),
        previousPackaging = AsrPackaging(
            584854814L, "89a7f411c02fa209099f0fa5b57328678bad49f8bfcc5d920e8ca172be852346",
            AsrFile("NOTICE.txt", 350L, "b27455604bc0855148334692c879a62e68722b5907c61b876e564c125a329133"),
            AsrFile("SHA256SUMS.txt", 494L, "c2d34834621806cffc8de84126dee28c94486b7cf521e4fef23d88b4b56a0e16"),
        ),
    )

    val haas = AsrBundle(
        "Haas-ja-v1.0-int8-v1.0.0", HAAS, 564376030L,
        "a5cfdc9d83cbc2072e9f2645962f5e8ed73141b0720965b24f24e807bafca7e0",
        listOf(
            AsrFile("decoder.int8.onnx", 11260338L, "d41c1ee6a9a1e18299cba5cb2989c2680a399426bdccca754ff359c0c5b8024d"),
            AsrFile("encoder.int8.onnx", 4477306L, "53d62d639a9dd3c475a93e99b772594771393062121faf98aaf271c67eac6818"),
            AsrFile("encoder.int8.onnx.data", 612273792L, "c0eccb6939d52f998123083cac3079ea8ef81247ecc6c6ad4682f602ef41a92c"),
            AsrFile("joiner.int8.onnx", 1995109L, "22e85a310e397304df3df151e881ef8772b2e8e4b4ec4db12ad29b0998183623"),
            AsrFile("LICENSE", 11358L, "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
            AsrFile("NOTICE.txt", 492L, "3d102ac6b98eec9ab1069c8d47d5c00944282206f10c74fc8375e1dc61bc84da"),
            AsrFile("tokens.txt", 28704L, "ec78b13c5d9f156cf0d5fdbd6b5aec5785680f319c92630c11d5d11b14b83a84"),
            AsrFile("SHA256SUMS.txt", 568L, "3d9e76b3b82c7f1814c8f53241476c2cb387a986cac198e7fde0e51460173b8f"),
        ),
        previousPackaging = AsrPackaging(
            564376031L, "3a37ed0797d8c06e0e2a9bc3564fa11f7b8d6558455cc893281c4e232b96491b",
            AsrFile("NOTICE.txt", 483L, "f34268142fae68b53258969730c44c1dc221312ba0165dd2bd8a4a9f0225726e"),
            AsrFile("SHA256SUMS.txt", 568L, "5a0a70f124fc6251ae536281808f19be2dbb886a70e1452fa8f619efc9186c42"),
        ),
    )

    val q06 = AsrBundle(
        "Qwen3-ASR-0.6B-int8-v1.0.0", QWEN_ASR, 716928234L,
        "26ef9301ae306eea79a1a9152a650a3d436734ce261c3072297ef3265dfdf949",
        listOf(
            AsrFile("conv_frontend.onnx", 44185354L, "41f08de57797de46557e7243b7e3aa93360ea03d2266d7b15ca57325829ec250"),
            AsrFile("decoder.int8.onnx", 1810848L, "b23a6aa2302eb70d78ed542671c8b568d375383994e5490d28be7dab2f8eedfe"),
            AsrFile("decoder.int8.onnx.data", 596592128L, "906dadb8ac465bd2aeea53e36b67a2f463546c4d588635662cfaecb93b14466d"),
            AsrFile("encoder.int8.onnx", 1529071L, "ca5327a191c9422fe560f634a80a3f0fdc5822ec9fb234df5fd21967f74850df"),
            AsrFile("encoder.int8.onnx.data", 175128576L, "c63c3e0ee190d10ac0c8e8cab975378d551f648faefa946dafcbc6a1bf917a78"),
            AsrFile("LICENSE", 11358L, "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
            AsrFile("NOTICE.txt", 288L, "91f90cef549925f62252cda50ea24c2736fa3f8940e528f7327a145fa2ed9c83"),
            AsrFile("tokenizer/chat_template.json", 1161L, "75a8cfca24f00de72d796fbfed6858fc9614ef3dabd8696684cc3bc03a9c58ff"),
            AsrFile("tokenizer/config.json", 6193L, "76d3ae4601ce939830b2517f4a6cadb86cc51316c3900af6b020b051c21a478c"),
            AsrFile("tokenizer/generation_config.json", 142L, "1da527824d81e07118facff437e03f2e24a23311e3bdeb2368973fe77e5f275c"),
            AsrFile("tokenizer/merges.txt", 1671853L, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
            AsrFile("tokenizer/preprocessor_config.json", 330L, "45e120a4eda2c20c5d7f2ea9354e63536bf35e27aa573fb7cdf78017b378770d"),
            AsrFile("tokenizer/tokenizer_config.json", 12487L, "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c"),
            AsrFile("tokenizer/vocab.json", 2776833L, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910"),
            AsrFile("SHA256SUMS.txt", 1237L, "63527a5671b34dccb6e4ad5f5a6495a708486ed4d0ec066fc04076f91e1adc5d"),
        ),
    )

    val q17 = AsrBundle(
        "Qwen3-ASR-1.7B-int8-v1.0.0", QWEN_ASR, 1838680881L,
        "1aa070fd1301ec8555c15e180eb18e94746820f2225dde3d2025c1122f2ad674",
        listOf(
            AsrFile("conv_frontend.onnx", 48124170L, "a74ead7d58d56f2ccbebd5d494c8169d800b2a04e9f6a0535555efcfe03344f0"),
            AsrFile("decoder.int8.onnx", 2962120L, "107e6ec01ef8d832bb7f4a4bd182c22b0568a205209c3ef0b3be7b73124ffd15"),
            AsrFile("decoder.int8.onnx.data", 1721058816L, "30845e790d1d656b19ba7848f55d21c0811f2c5ce49fe2b051d6b736c9037e27"),
            AsrFile("encoder.int8.onnx", 2312817L, "bb02f688ec21f0c209ca6b47f9f4cc7ba1eb92fbd0179740082d5d74de806a03"),
            AsrFile("encoder.int8.onnx.data", 305135616L, "37425f49973d13d692b01e6916d51235b1b438bd4fc92b0485e98f5fe9572c57"),
            AsrFile("LICENSE", 11358L, "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
            AsrFile("NOTICE.txt", 288L, "587a70e8130730063f777c3e48b6a7ce404680880cbb160bbe33272f0ce25b32"),
            AsrFile("tokenizer/chat_template.json", 1161L, "75a8cfca24f00de72d796fbfed6858fc9614ef3dabd8696684cc3bc03a9c58ff"),
            AsrFile("tokenizer/config.json", 6194L, "2e74a751548b8ad7d7526d29365ad8144c345d8b412b1152d25dc6698452712f"),
            AsrFile("tokenizer/generation_config.json", 142L, "1da527824d81e07118facff437e03f2e24a23311e3bdeb2368973fe77e5f275c"),
            AsrFile("tokenizer/merges.txt", 1671853L, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
            AsrFile("tokenizer/preprocessor_config.json", 330L, "45e120a4eda2c20c5d7f2ea9354e63536bf35e27aa573fb7cdf78017b378770d"),
            AsrFile("tokenizer/tokenizer_config.json", 12487L, "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c"),
            AsrFile("tokenizer/vocab.json", 2776833L, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910"),
            AsrFile("SHA256SUMS.txt", 1237L, "ce94022af84fe180b9be799ce5adfce124d1efe220054eaa04bc5fd653ae36a6"),
        ),
    )

    val all = listOf(sv, sv5, sv8, sv10, ja, v3, haas, q06, q17)
    fun byName(name: String) = all.single { it.name == name }
    fun npu(seconds: Int): AsrBundle = when (seconds) {
        5 -> sv5
        8 -> sv8
        10 -> sv10
        else -> error("不支持的 SenseVoice NPU 时长")
    }
}
