import QtQuick
import QtQuick.Controls
import QtQuick.Layouts

GlassPanel {
    id: drawer
    property bool open: false
    property int currentTab: 0
    readonly property color accent: "#5CE1E6"

    width: 340
    radius: 16
    glassOpacity: 0.86
    borderOpacity: 0.16

    signal requestOpenUrl(string raw)
    signal requestOpenFile()
    signal requestDisclaimer()

    ColumnLayout {
        anchors.fill: parent
        anchors.margins: 14
        spacing: 12

        RowLayout {
            Layout.fillWidth: true
            Text {
                text: "控制台"
                color: "#F3F6FA"
                font.pixelSize: 15
                font.bold: true
                Layout.fillWidth: true
            }
            Text {
                text: "×"
                color: "#A8B3C5"
                font.pixelSize: 20
                padding: 4
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: drawer.open = false
                }
            }
        }

        // 4-tab pill switcher
        RowLayout {
            Layout.fillWidth: true
            spacing: 4
            Repeater {
                model: ["投影", "字幕", "画质", "传输"]
                delegate: Rectangle {
                    Layout.fillWidth: true
                    height: 30
                    radius: 8
                    color: drawer.currentTab === index
                           ? Qt.rgba(0.36, 0.88, 0.90, 0.22)
                           : Qt.rgba(1, 1, 1, 0.05)
                    border.width: 1
                    border.color: drawer.currentTab === index ? drawer.accent : "transparent"

                    Text {
                        anchors.centerIn: parent
                        text: modelData
                        color: drawer.currentTab === index ? drawer.accent : "#C4CEDB"
                        font.pixelSize: 12
                        font.bold: drawer.currentTab === index
                    }
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: drawer.currentTab = index
                    }
                }
            }
        }

        Rectangle { Layout.fillWidth: true; height: 1; color: Qt.rgba(1, 1, 1, 0.08) }

        StackLayout {
            Layout.fillWidth: true
            Layout.fillHeight: true
            currentIndex: drawer.currentTab

            // Tab 0: Projection
            ColumnLayout {
                spacing: 12
                Text { text: "投影模式"; color: "#9AA7BA"; font.pixelSize: 12 }
                GridLayout {
                    columns: 3
                    columnSpacing: 6
                    rowSpacing: 6
                    Layout.fillWidth: true
                    Repeater {
                        model: ["2D", "VR180", "VR360", "EAC", "Fisheye"]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 32
                            radius: 8
                            color: playerCtrl.projectionMode === modelData
                                   ? drawer.accent : Qt.rgba(1, 1, 1, 0.07)
                            Text {
                                anchors.centerIn: parent
                                text: modelData
                                color: playerCtrl.projectionMode === modelData ? "#0B1016" : "#E5ECF4"
                                font.pixelSize: 12
                                font.bold: playerCtrl.projectionMode === modelData
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.projectionMode = modelData
                            }
                        }
                    }
                }

                Text { text: "立体格式"; color: "#9AA7BA"; font.pixelSize: 12 }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    Repeater {
                        model: ["MONO", "SBS", "TAB"]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 30
                            radius: 8
                            color: playerCtrl.stereoMode === modelData
                                   ? drawer.accent : Qt.rgba(1, 1, 1, 0.07)
                            Text {
                                anchors.centerIn: parent
                                text: modelData
                                color: playerCtrl.stereoMode === modelData ? "#0B1016" : "#E5ECF4"
                                font.pixelSize: 12
                                font.bold: playerCtrl.stereoMode === modelData
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.stereoMode = modelData
                            }
                        }
                    }
                }

                RowLayout {
                    Layout.fillWidth: true
                    Text { text: "视野 FOV: " + Math.round(playerCtrl.fov) + "°"; color: "#D4DCE8"; font.pixelSize: 12 }
                    Item { Layout.fillWidth: true }
                    GlassButton {
                        compact: true
                        text: "归中 (R)"
                        onClicked: playerCtrl.recenterVr()
                    }
                }
                GlassSlider {
                    Layout.fillWidth: true
                    from: 45; to: 140
                    value: playerCtrl.fov
                    onMoved: playerCtrl.fov = value
                }

                RowLayout {
                    Layout.fillWidth: true
                    visible: playerCtrl.stereoMode !== "MONO"
                    spacing: 6
                    Text { text: "显示画面"; color: "#9AA7BA"; font.pixelSize: 12; Layout.preferredWidth: 56 }
                    Repeater {
                        model: [
                            { label: "左眼", swap: false },
                            { label: "右眼", swap: true }
                        ]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 28
                            radius: 8
                            color: playerCtrl.swapEyes === modelData.swap
                                   ? drawer.accent : Qt.rgba(1, 1, 1, 0.07)
                            Text {
                                anchors.centerIn: parent
                                text: modelData.label
                                color: playerCtrl.swapEyes === modelData.swap ? "#0B1016" : "#E5ECF4"
                                font.pixelSize: 12
                                font.bold: playerCtrl.swapEyes === modelData.swap
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    playerCtrl.swapEyes = modelData.swap
                                    playerCtrl.showToast("已切换：" + modelData.label + "画面")
                                }
                            }
                        }
                    }
                }

                CheckBox {
                    text: "交换左右眼（等效切换左/右眼）"
                    checked: playerCtrl.swapEyes
                    onToggled: playerCtrl.swapEyes = checked
                    palette.windowText: "#D4DCE8"
                }
                Item { Layout.fillHeight: true }
            }

            // Tab 1: Subtitles & TinyASR
            Flickable {
                contentWidth: width
                contentHeight: subTabCol.implicitHeight
                clip: true
                ColumnLayout {
                    id: subTabCol
                    width: parent.width
                    spacing: 10
                CheckBox {
                    text: "启用 TinyASR 实时字幕（单一流式 VAD）"
                    checked: playerCtrl.aiSubEnabled
                    onToggled: playerCtrl.aiSubEnabled = checked
                    palette.windowText: "#E5ECF4"
                }
                CheckBox {
                    text: "启用 tinylid 自动识别语言路由（78 语种）"
                    checked: playerCtrl.autoLangRoute
                    onToggled: playerCtrl.autoLangRoute = checked
                    palette.windowText: "#D4DCE8"
                }
                Text { text: "语言包（按需下载 · 断点复用）"; color: "#9AA7BA"; font.pixelSize: 12 }
                RowLayout {
                    visible: tinyAsr.downloading
                    Layout.fillWidth: true
                    spacing: 8
                    Text {
                        text: tinyAsr.downloadText
                        color: drawer.accent
                        font.pixelSize: 11
                        Layout.fillWidth: true
                        elide: Text.ElideRight
                    }
                    GlassButton {
                        compact: true
                        danger: true
                        text: "取消"
                        onClicked: tinyAsr.cancelDownload()
                    }
                }
                Rectangle {
                    visible: tinyAsr.downloading
                    Layout.fillWidth: true
                    height: 4
                    radius: 2
                    color: Qt.rgba(1, 1, 1, 0.14)
                    Rectangle {
                        width: parent.width * Math.max(0, Math.min(1, tinyAsr.downloadProgress / 100.0))
                        height: parent.height
                        radius: 2
                        color: drawer.accent
                    }
                }
                // tinylid 自动路由模型下载条
                Rectangle {
                    Layout.fillWidth: true
                    height: 28
                    radius: 8
                    color: tinyAsr.lidReady ? Qt.rgba(0.36, 0.88, 0.90, 0.18) : Qt.rgba(1, 1, 1, 0.06)
                    border.width: 1
                    border.color: tinyAsr.lidReady ? drawer.accent : Qt.rgba(1, 1, 1, 0.10)
                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 10
                        anchors.rightMargin: 10
                        Text { text: "tinylid 自动语种路由（78 语种）"; color: "#DCE4EF"; font.pixelSize: 11; Layout.fillWidth: true }
                        Text {
                            text: tinyAsr.lidReady ? "已就绪 ✓" : (tinyAsr.downloadingId === "tinylid" ? tinyAsr.downloadProgress + "%" : "下载 4M")
                            color: tinyAsr.lidReady ? drawer.accent : "#B0BDCE"
                            font.pixelSize: 10
                            font.bold: true
                        }
                    }
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        enabled: !tinyAsr.downloading && !tinyAsr.lidReady
                        onClicked: tinyAsr.downloadPack("tinylid", "tinylid.bin.gz")
                    }
                }
                GridLayout {
                    Layout.fillWidth: true
                    columns: 4
                    columnSpacing: 5
                    rowSpacing: 5
                    Repeater {
                        model: [
                            { id: "zh", label: "中文", gz: "zh.tzf.gz", mb: "36M" },
                            { id: "ja", label: "日语", gz: "ja.tzf.gz", mb: "37M" },
                            { id: "ko", label: "韩语", gz: "ko.tzf.gz", mb: "36M" },
                            { id: "yue", label: "粤语", gz: "yue.tzf.gz", mb: "38M" },
                            { id: "en-es-it-pt", label: "英/西", gz: "en-es-it-pt.tzf.gz", mb: "31M" },
                            { id: "en-ru-uk", label: "俄/乌", gz: "en-ru-uk.tzf.gz", mb: "32M" },
                            { id: "fr-de", label: "法/德", gz: "fr-de.tzf.gz", mb: "31M" },
                            { id: "vi", label: "越南", gz: "vi.tzf.gz", mb: "35M" }
                        ]
                        delegate: Rectangle {
                            readonly property bool ready: {
                                // re-evaluate on stateChanged via tinyAsr.availablePacks
                                var _ = tinyAsr.availablePacks.length
                                return tinyAsr.isPackReady(modelData.id)
                            }
                            readonly property bool active: playerCtrl.asrPack === modelData.id
                            Layout.fillWidth: true
                            height: 30
                            radius: 8
                            color: active && ready
                                   ? drawer.accent
                                   : ready ? Qt.rgba(0.36, 0.88, 0.90, 0.16)
                                           : Qt.rgba(1, 1, 1, 0.06)
                            border.width: 1
                            border.color: ready ? drawer.accent : Qt.rgba(1, 1, 1, 0.10)
                            Text {
                                anchors.centerIn: parent
                                text: modelData.label + (ready ? " ✓" : " " + modelData.mb)
                                color: (active && ready) ? "#0B1016" : (ready ? drawer.accent : "#C7D2E0")
                                font.pixelSize: 10
                                font.bold: ready
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                enabled: !tinyAsr.downloading
                                onClicked: {
                                    if (ready) {
                                        playerCtrl.asrPack = modelData.id
                                        if (playerCtrl.hasMedia && playerCtrl.aiSubEnabled) {
                                            tinyAsr.startForMedia(playerCtrl.mediaSource.toString(), modelData.id, false)
                                        }
                                    } else {
                                        tinyAsr.downloadPack(modelData.id, modelData.gz)
                                    }
                                }
                            }
                        }
                    }
                }
                Text {
                    Layout.fillWidth: true
                    wrapMode: Text.WordWrap
                    color: tinyAsr.linked ? drawer.accent : "#8090A6"
                    font.pixelSize: 11
                    text: tinyAsr.linked
                          ? "状态：" + tinyAsr.statusText + "（已生成 " + tinyAsr.cueCount + " 条）\n已就绪模型包：" + (tinyAsr.availablePacks.length > 0 ? tinyAsr.availablePacks.join(" / ") : "无")
                          : "引擎状态：未链接 TinyASR 静态库"
                }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 8
                    GlassButton {
                        Layout.fillWidth: true
                        compact: true
                        primary: true
                        text: tinyAsr.running ? "重新识别" : "开始识别"
                        enabled: playerCtrl.hasMedia && tinyAsr.linked
                        onClicked: tinyAsr.startForMedia(playerCtrl.mediaSource.toString(), playerCtrl.asrPack, playerCtrl.autoLangRoute)
                    }
                    GlassButton {
                        Layout.fillWidth: true
                        compact: true
                        text: "停止"
                        enabled: tinyAsr.running
                        onClicked: tinyAsr.stop()
                    }
                }

                Rectangle { Layout.fillWidth: true; height: 1; color: Qt.rgba(1, 1, 1, 0.08) }

                CheckBox {
                    text: "启用实时双语翻译"
                    checked: translator.enabled
                    onToggled: translator.enabled = checked
                    palette.windowText: "#E5ECF4"
                }
                Text { text: "翻译引擎（默认 B 站 Index-Translate）"; color: "#9AA7BA"; font.pixelSize: 11 }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 5
                    Repeater {
                        model: [
                            { id: "bilibili", label: "B站" },
                            { id: "bing", label: "Bing" },
                            { id: "mymemory", label: "MyMem" },
                            { id: "google", label: "Google" },
                            { id: "openai", label: "API" }
                        ]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 28
                            radius: 8
                            color: translator.engine === modelData.id
                                   ? drawer.accent : Qt.rgba(1, 1, 1, 0.07)
                            Text {
                                anchors.centerIn: parent
                                text: modelData.label
                                color: translator.engine === modelData.id ? "#0B1016" : "#E5ECF4"
                                font.pixelSize: 10
                                font.bold: translator.engine === modelData.id
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: translator.engine = modelData.id
                            }
                        }
                    }
                }
                Text {
                    Layout.fillWidth: true
                    text: "翻译状态：" + translator.statusText
                    color: "#8EA0B8"
                    font.pixelSize: 10
                    elide: Text.ElideRight
                }
                Text { text: "目标语言"; color: "#9AA7BA"; font.pixelSize: 12 }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    Repeater {
                        model: [
                            { code: "zh-CN", label: "中文" },
                            { code: "en", label: "EN" },
                            { code: "ja", label: "日本語" },
                            { code: "ko", label: "한국어" }
                        ]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 28
                            radius: 8
                            color: translator.targetLang === modelData.code
                                   ? drawer.accent : Qt.rgba(1, 1, 1, 0.07)
                            Text {
                                anchors.centerIn: parent
                                text: modelData.label
                                color: translator.targetLang === modelData.code ? "#0B1016" : "#E5ECF4"
                                font.pixelSize: 11
                                font.bold: translator.targetLang === modelData.code
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: translator.targetLang = modelData.code
                            }
                        }
                    }
                }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    Repeater {
                        model: [
                            { id: "bilingual", label: "双语" },
                            { id: "translated", label: "仅译文" },
                            { id: "original", label: "仅原文" }
                        ]
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 28
                            radius: 8
                            color: translator.displayMode === modelData.id
                                   ? Qt.rgba(0.36, 0.88, 0.90, 0.25) : Qt.rgba(1, 1, 1, 0.07)
                            border.width: 1
                            border.color: translator.displayMode === modelData.id ? drawer.accent : "transparent"
                            Text {
                                anchors.centerIn: parent
                                text: modelData.label
                                color: translator.displayMode === modelData.id ? drawer.accent : "#E5ECF4"
                                font.pixelSize: 11
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: translator.displayMode = modelData.id
                            }
                        }
                    }
                }
                Rectangle { Layout.fillWidth: true; height: 1; color: Qt.rgba(1, 1, 1, 0.08) }

                Text { text: "个性化样式（自动保存）"; color: "#9AA7BA"; font.pixelSize: 12 }
                RowLayout {
                    Layout.fillWidth: true
                    Text { text: "字号 " + playerCtrl.subFontSize + "px"; color: "#D4DCE8"; font.pixelSize: 11; Layout.preferredWidth: 74 }
                    GlassSlider {
                        Layout.fillWidth: true
                        from: 14; to: 38; stepSize: 1
                        value: playerCtrl.subFontSize
                        onMoved: playerCtrl.subFontSize = Math.round(value)
                    }
                }
                RowLayout {
                    Layout.fillWidth: true
                    Text { text: "高度 +" + playerCtrl.subBottomMargin + "px"; color: "#D4DCE8"; font.pixelSize: 11; Layout.preferredWidth: 74 }
                    GlassSlider {
                        Layout.fillWidth: true
                        from: 0; to: 220; stepSize: 4
                        value: playerCtrl.subBottomMargin
                        onMoved: playerCtrl.subBottomMargin = Math.round(value)
                    }
                }
                RowLayout {
                    Layout.fillWidth: true
                    Text { text: "背景 " + Math.round(playerCtrl.subBgOpacity * 100) + "%"; color: "#D4DCE8"; font.pixelSize: 11; Layout.preferredWidth: 74 }
                    GlassSlider {
                        Layout.fillWidth: true
                        from: 0; to: 0.95; stepSize: 0.05
                        value: playerCtrl.subBgOpacity
                        onMoved: playerCtrl.subBgOpacity = value
                    }
                }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    Text { text: "原文色"; color: "#9AA7BA"; font.pixelSize: 11; Layout.preferredWidth: 42 }
                    Repeater {
                        model: ["#F6FAFF", "#FFE066", "#5CE1E6", "#A3F7B5", "#FFB7C5"]
                        delegate: Rectangle {
                            width: 22; height: 22; radius: 11
                            color: modelData
                            border.width: playerCtrl.subTextColor === modelData ? 2 : 1
                            border.color: playerCtrl.subTextColor === modelData ? drawer.accent : Qt.rgba(1, 1, 1, 0.25)
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.subTextColor = modelData
                            }
                        }
                    }
                    Item { Layout.fillWidth: true }
                }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    Text { text: "译文色"; color: "#9AA7BA"; font.pixelSize: 11; Layout.preferredWidth: 42 }
                    Repeater {
                        model: ["#5CE1E6", "#F6FAFF", "#FFE066", "#FFB347"]
                        delegate: Rectangle {
                            width: 22; height: 22; radius: 11
                            color: modelData
                            border.width: playerCtrl.subTransColor === modelData ? 2 : 1
                            border.color: playerCtrl.subTransColor === modelData ? "#FFFFFF" : Qt.rgba(1, 1, 1, 0.25)
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.subTransColor = modelData
                            }
                        }
                    }
                    Item { Layout.fillWidth: true }
                    CheckBox {
                        text: "隐藏标点"
                        checked: playerCtrl.subHidePunctuation
                        onToggled: playerCtrl.subHidePunctuation = checked
                        palette.windowText: "#D4DCE8"
                    }
                    CheckBox {
                        text: "粗体"
                        checked: playerCtrl.subBold
                        onToggled: playerCtrl.subBold = checked
                        palette.windowText: "#D4DCE8"
                    }
                }
                Item { Layout.fillHeight: true }
                }
            }

            // Tab 2: Enhancement & Restoration
            ColumnLayout {
                spacing: 12
                Text { text: "色块画质修复引擎"; color: "#9AA7BA"; font.pixelSize: 12 }
                Repeater {
                    model: [
                        { id: "Off", desc: "关闭（零额外 GPU 开销）" },
                        { id: "BasicVSRMobile", desc: "3 帧双向 NCNN Vulkan（轻量实时 · 2.38MB）" },
                        { id: "PC Lada (BasicVSR++)", desc: "桌面独显高画质时序修复（需 Python/ONNX 伴侣）" }
                    ]
                    delegate: Rectangle {
                        Layout.fillWidth: true
                        height: 54
                        radius: 10
                        color: playerCtrl.restoreEngine === modelData.id
                               ? Qt.rgba(0.36, 0.88, 0.90, 0.18)
                               : Qt.rgba(1, 1, 1, 0.05)
                        border.width: 1
                        border.color: playerCtrl.restoreEngine === modelData.id
                                      ? drawer.accent : Qt.rgba(1, 1, 1, 0.08)
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 10
                            spacing: 2
                            Text {
                                text: modelData.id
                                color: playerCtrl.restoreEngine === modelData.id ? drawer.accent : "#EEF2F7"
                                font.pixelSize: 12
                                font.bold: true
                            }
                            Text {
                                text: modelData.desc
                                color: "#8F9EB3"
                                font.pixelSize: 10
                                elide: Text.ElideRight
                                Layout.fillWidth: true
                            }
                        }
                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: playerCtrl.restoreEngine = modelData.id
                        }
                    }
                }
                Item { Layout.fillHeight: true }
            }

            // Tab 3: Streams & Links
            ColumnLayout {
                spacing: 10
                Text { text: "打开网络流 / 磁力 / eD2K"; color: "#9AA7BA"; font.pixelSize: 12 }
                TextField {
                    id: urlInput
                    Layout.fillWidth: true
                    placeholderText: "https:// · magnet:?xt=... · ed2k://..."
                    color: "#EEF2F7"
                    placeholderTextColor: "#6B7A90"
                    background: Rectangle {
                        radius: 8
                        color: Qt.rgba(1, 1, 1, 0.07)
                        border.width: 1
                        border.color: urlInput.activeFocus ? drawer.accent : Qt.rgba(1, 1, 1, 0.12)
                    }
                    onAccepted: webSniffer.sniffUrl(text)
                }
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 6
                    GlassButton {
                        Layout.fillWidth: true
                        primary: true
                        compact: true
                        text: webSniffer.busy ? "嗅探中…" : "嗅探视频"
                        enabled: !webSniffer.busy && urlInput.text.trim().length > 0
                        onClicked: webSniffer.sniffUrl(urlInput.text)
                    }
                    GlassButton {
                        Layout.fillWidth: true
                        compact: true
                        text: "直接播放"
                        enabled: urlInput.text.trim().length > 0
                        onClicked: drawer.requestOpenUrl(urlInput.text)
                    }
                    GlassButton {
                        Layout.fillWidth: true
                        compact: true
                        text: "浏览器打开"
                        enabled: urlInput.text.trim().length > 0
                        onClicked: {
                            var u = urlInput.text.trim()
                            if (u.indexOf("://") < 0) u = "https://" + u
                            webBrowser.openUrl(u)
                        }
                    }
                }
                GlassButton {
                    Layout.fillWidth: true
                    compact: true
                    text: "打开本地文件"
                    onClicked: drawer.requestOpenFile()
                }
                Text {
                    Layout.fillWidth: true
                    wrapMode: Text.WordWrap
                    color: "#8EA0B8"
                    font.pixelSize: 10
                    text: webSniffer.statusText + (webSniffer.pageTitle.length > 0 ? "\n网页：" + webSniffer.pageTitle : "")
                }
                Flickable {
                    visible: webSniffer.candidates.length > 0
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    contentWidth: width
                    contentHeight: candCol.implicitHeight
                    clip: true
                    ColumnLayout {
                        id: candCol
                        width: parent.width
                        spacing: 5
                        Repeater {
                            model: webSniffer.candidates
                            delegate: Rectangle {
                                Layout.fillWidth: true
                                height: 38
                                radius: 8
                                color: Qt.rgba(0.36, 0.88, 0.90, 0.12)
                                border.width: 1
                                border.color: Qt.rgba(0.36, 0.88, 0.90, 0.30)
                                RowLayout {
                                    anchors.fill: parent
                                    anchors.leftMargin: 8
                                    anchors.rightMargin: 8
                                    spacing: 6
                                    Rectangle {
                                        height: 18
                                        implicitWidth: kindTxt.implicitWidth + 10
                                        radius: 4
                                        color: drawer.accent
                                        Text {
                                            id: kindTxt
                                            anchors.centerIn: parent
                                            text: modelData.kind
                                            color: "#081016"
                                            font.pixelSize: 9
                                            font.bold: true
                                        }
                                    }
                                    Text {
                                        Layout.fillWidth: true
                                        text: modelData.title
                                        color: "#E8EFF7"
                                        font.pixelSize: 11
                                        elide: Text.ElideMiddle
                                    }
                                    Text {
                                        text: "播放"
                                        color: drawer.accent
                                        font.pixelSize: 11
                                        font.bold: true
                                    }
                                }
                                MouseArea {
                                    anchors.fill: parent
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: drawer.requestOpenUrl(modelData.url)
                                }
                            }
                        }
                    }
                }
                Text {
                    Layout.fillWidth: true
                    wrapMode: Text.WordWrap
                    color: "#8090A6"
                    font.pixelSize: 11
                    text: "快捷键：Ctrl+V 可直接粘贴并播放剪贴板中的视频链接、magnet: 或 ed2k://。"
                }
                GlassButton {
                    compact: true
                    text: "免责声明与开源许可"
                    onClicked: drawer.requestDisclaimer()
                }
                Item { Layout.fillHeight: true }
            }
        }
    }
}
