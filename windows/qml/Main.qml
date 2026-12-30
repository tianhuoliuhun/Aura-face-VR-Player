import QtQuick
import QtQuick.Controls
import QtQuick.Dialogs
import QtQuick.Layouts
import AuraLens 1.0

ApplicationWindow {
    id: win
    width: 1280
    height: 760
    minimumWidth: 860
    minimumHeight: 520
    visible: true
    title: "Aura Lens"
    color: "#090C11"
    flags: Qt.Window | Qt.FramelessWindowHint | (playerCtrl.alwaysOnTop ? Qt.WindowStaysOnTopHint : 0)

    readonly property color accent: "#5CE1E6"
    property bool chromeVisible: true
    property bool isFullscreen: win.visibility === Window.FullScreen
    property bool _loadingFromBrowser: false
    property real savedVolume: 0.85

    function wakeChrome() {
        win.chromeVisible = true
        idleTimer.restart()
    }

    function toggleFullscreen() {
        if (win.visibility === Window.FullScreen) {
            win.showNormal()
        } else {
            win.showFullScreen()
        }
    }

    Timer {
        id: idleTimer
        interval: 5000
        repeat: false
        onTriggered: {
            if (playerCtrl.hasMedia && !inspector.open && mpvItem.playing) {
                win.chromeVisible = false
            }
        }
    }

    Timer {
        id: toastTimer
        interval: 2400
        repeat: false
        onTriggered: toastBanner.opacity = 0
    }

    Connections {
        target: playerCtrl
        function onStatusToastChanged() {
            toastBanner.opacity = 1
            toastTimer.restart()
        }
        function onSourceChanged() {
            if (win._loadingFromBrowser) {
                win.wakeChrome()
                return
            }
            if (playerCtrl.hasMedia) {
                mpvItem.load(playerCtrl.mediaSource)
                analytics.logEvent("play_media", { projection: playerCtrl.projectionMode, stereo: playerCtrl.stereoMode })
                translator.clear()
                if (playerCtrl.aiSubEnabled) {
                    tinyAsr.setHttpContext("", "", "")
                    tinyAsr.startForMedia(playerCtrl.mediaSource.toString(), playerCtrl.asrPack, playerCtrl.autoLangRoute)
                    analytics.logEvent("asr_start", { lang: playerCtrl.asrPack, auto_route: playerCtrl.autoLangRoute })
                }
                win.wakeChrome()
            } else {
                tinyAsr.stop()
                translator.clear()
                mpvItem.stop()
            }
        }
        function onAiStateChanged() {
            if (!playerCtrl.aiSubEnabled) {
                tinyAsr.stop()
            } else if (playerCtrl.hasMedia && !tinyAsr.running) {
                tinyAsr.startForMedia(playerCtrl.mediaSource.toString(), playerCtrl.asrPack, playerCtrl.autoLangRoute)
            }
        }
    }

    Connections {
        target: tinyAsr
        function onSubtitleChanged() {
            translator.translateText(tinyAsr.currentSubtitle)
            // Keep upcoming cues warm in cache so next lines render instantaneously
            translator.prefetchBatch(tinyAsr.upcomingTexts(mpvItem.positionMs, 8))
        }
        function onCuesAdded(texts) {
            translator.prefetchBatch(texts)
        }
    }

    Connections {
        target: translator
        function onConfigChanged() {
            if (translator.enabled && playerCtrl.hasMedia) {
                translator.prefetchBatch(tinyAsr.upcomingTexts(mpvItem.positionMs, 8))
            }
        }
    }

    FileDialog {
        id: fileDialog
        title: "选择视频、种子或字幕"
        nameFilters: [
            "媒体与字幕 (*.mp4 *.mkv *.webm *.avi *.mov *.m3u8 *.torrent *.srt *.ass *.vtt)",
            "所有文件 (*)"
        ]
        onAccepted: playerCtrl.openLocalFile(selectedFile)
    }

    // Full-viewport keyboard shortcuts
    Item {
        id: shortcutScope
        anchors.fill: parent
        focus: true

        Keys.onSpacePressed: {
            if (!playerCtrl.hasMedia) return
            mpvItem.togglePlayPause()
            playerCtrl.showToast(mpvItem.playing ? "暂停" : "播放")
            win.wakeChrome()
        }
        Keys.onLeftPressed: (event) => {
            if (!playerCtrl.hasMedia) return
            const step = (event.modifiers & Qt.ShiftModifier) ? 30000 : 5000
            mpvItem.seekMs(Math.max(0, mpvItem.positionMs - step))
            playerCtrl.showToast("快退 " + (step / 1000) + "s")
            win.wakeChrome()
        }
        Keys.onRightPressed: (event) => {
            if (!playerCtrl.hasMedia) return
            const step = (event.modifiers & Qt.ShiftModifier) ? 30000 : 5000
            mpvItem.seekMs(Math.min(mpvItem.durationMs, mpvItem.positionMs + step))
            playerCtrl.showToast("快进 " + (step / 1000) + "s")
            win.wakeChrome()
        }
        Keys.onUpPressed: {
            volumeSlider.value = Math.min(1.0, volumeSlider.value + 0.05)
            playerCtrl.showToast("音量 " + Math.round(volumeSlider.value * 100) + "%")
            win.wakeChrome()
        }
        Keys.onDownPressed: {
            volumeSlider.value = Math.max(0.0, volumeSlider.value - 0.05)
            playerCtrl.showToast("音量 " + Math.round(volumeSlider.value * 100) + "%")
            win.wakeChrome()
        }
        Keys.onPressed: (event) => {
            if (event.key === Qt.Key_F) {
                win.toggleFullscreen()
            } else if (event.key === Qt.Key_K && playerCtrl.hasMedia) {
                mpvItem.togglePlayPause()
                win.wakeChrome()
            } else if (event.key === Qt.Key_M) {
                if (volumeSlider.value > 0.001) {
                    win.savedVolume = volumeSlider.value
                    volumeSlider.value = 0.0
                    playerCtrl.showToast("已静音 (M)")
                } else {
                    volumeSlider.value = win.savedVolume > 0.05 ? win.savedVolume : 0.8
                    playerCtrl.showToast("取消静音 · 音量 " + Math.round(volumeSlider.value * 100) + "%")
                }
                win.wakeChrome()
            } else if (event.key === Qt.Key_BracketLeft) {
                mpvItem.speed = Math.max(0.5, mpvItem.speed - 0.25)
                playerCtrl.showToast("倍速 " + mpvItem.speed.toFixed(2) + "x")
            } else if (event.key === Qt.Key_BracketRight) {
                mpvItem.speed = Math.min(3.0, mpvItem.speed + 0.25)
                playerCtrl.showToast("倍速 " + mpvItem.speed.toFixed(2) + "x")
            } else if (event.key === Qt.Key_Backslash) {
                mpvItem.speed = 1.0
                playerCtrl.showToast("倍速已重置 1.00x")
            } else if (event.key === Qt.Key_D || event.key === Qt.Key_S) {
                playerCtrl.aiSubEnabled = !playerCtrl.aiSubEnabled
            } else if (event.key === Qt.Key_C) {
                const modes = ["bilingual", "translated", "original"]
                const labels = { bilingual: "双语", translated: "仅译文", original: "仅原文" }
                const next = modes[(modes.indexOf(translator.displayMode) + 1) % modes.length]
                translator.displayMode = next
                playerCtrl.showToast("字幕显示：" + labels[next])
            } else if (event.key === Qt.Key_R) {
                playerCtrl.recenterVr()
            } else if (event.key === Qt.Key_T) {
                playerCtrl.alwaysOnTop = !playerCtrl.alwaysOnTop
                playerCtrl.showToast(playerCtrl.alwaysOnTop ? "窗口已置顶" : "取消置顶")
            } else if (event.key === Qt.Key_O && (event.modifiers & Qt.ControlModifier)) {
                fileDialog.open()
            } else if (event.key === Qt.Key_V && (event.modifiers & Qt.ControlModifier)) {
                playerCtrl.openFromClipboard()
            } else if (event.key === Qt.Key_Escape) {
                if (win.isFullscreen) win.showNormal()
                else if (inspector.open) inspector.open = false
            }
        }

        // Real libmpv + OpenGL 3.3 VR GLSL Shader Canvas
        MpvVrItem {
            id: mpvItem
            anchors.fill: parent
            visible: playerCtrl.hasMedia
            projectionMode: playerCtrl.projectionMode
            stereoMode: playerCtrl.stereoMode
            swapEyes: playerCtrl.swapEyes
            fov: playerCtrl.fov
            yaw: playerCtrl.yaw
            pitch: playerCtrl.pitch
            volume: volumeSlider.value
            onPositionMsChanged: tinyAsr.updatePositionMs(positionMs)
            onPlaybackError: (msg) => playerCtrl.showToast(msg)
            onBrowserFallbackRequested: (url, reason) => {
                playerCtrl.showToast(reason)
                webBrowser.openUrl(url)
            }
        }

        Connections {
            target: webBrowser
            function onPlayStreamRequested(streamUrl, pageUrl, cookie, userAgent, title) {
                // Suppress duplicate bare loadfile/TinyASR triggers fired by onSourceChanged
                win._loadingFromBrowser = true
                tinyAsr.setHttpContext(pageUrl, cookie, userAgent)
                playerCtrl.openStreamOrLink(streamUrl)
                win._loadingFromBrowser = false
                translator.clear()
                mpvItem.loadWithHeaders(streamUrl, pageUrl, cookie, userAgent)
                analytics.logEvent("play_media", { projection: playerCtrl.projectionMode, stereo: playerCtrl.stereoMode })
                if (playerCtrl.aiSubEnabled) {
                    tinyAsr.startForMedia(streamUrl, playerCtrl.asrPack, playerCtrl.autoLangRoute)
                }
                win.wakeChrome()
                if (title && title.length > 0) {
                    playerCtrl.showToast("已带浏览器 Cookie 播放：" + title.slice(0, 36))
                } else {
                    playerCtrl.showToast("已带浏览器 Cookie 打开视频流")
                }
            }
        }

        // Pointer drag for VR pan, wheel for FOV zoom, drop-to-play
        DropArea {
            anchors.fill: parent
            onDropped: (drop) => {
                if (drop.hasUrls) playerCtrl.handleDroppedUrls(drop.urls)
            }
        }

        MouseArea {
            id: canvasMouse
            anchors.fill: parent
            hoverEnabled: true
            property real lastX: 0
            property real lastY: 0
            onPositionChanged: (mouse) => {
                win.wakeChrome()
                if (pressed && playerCtrl.projectionMode !== "2D") {
                    playerCtrl.panVr((mouse.x - lastX) * 0.25, (lastY - mouse.y) * 0.25)
                    lastX = mouse.x
                    lastY = mouse.y
                }
            }
            onPressed: (mouse) => {
                shortcutScope.forceActiveFocus()
                lastX = mouse.x
                lastY = mouse.y
            }
            onDoubleClicked: win.toggleFullscreen()
            onWheel: (wheel) => {
                if (playerCtrl.projectionMode !== "2D") {
                    playerCtrl.zoomFov(wheel.angleDelta.y > 0 ? -4 : 4)
                } else {
                    volumeSlider.value = Math.max(0, Math.min(1, volumeSlider.value + (wheel.angleDelta.y > 0 ? 0.05 : -0.05)))
                }
                win.wakeChrome()
            }
        }

        // Home / Empty Drop Zone
        GlassPanel {
            visible: !playerCtrl.hasMedia
            anchors.centerIn: parent
            width: Math.min(620, parent.width - 80)
            height: playerCtrl.recentItems.length > 0 ? 380 : 270
            radius: 22
            glassOpacity: 0.78

            ColumnLayout {
                anchors.fill: parent
                anchors.margins: 32
                spacing: 16

                Image {
                    Layout.alignment: Qt.AlignHCenter
                    source: "qrc:/qt/qml/AuraLens/assets/app_icon.png"
                    width: 68
                    height: 68
                    Layout.preferredWidth: 68
                    Layout.preferredHeight: 68
                    smooth: true
                    mipmap: true
                }
                Text {
                    Layout.alignment: Qt.AlignHCenter
                    text: "AURA LENS"
                    color: win.accent
                    font.pixelSize: 26
                    font.bold: true
                    font.letterSpacing: 4
                }
                Text {
                    Layout.alignment: Qt.AlignHCenter
                    text: "拖入视频 / .torrent / 字幕文件，或 Ctrl+V 粘贴磁力 / eD2K / 网络流"
                    color: "#B4C0D0"
                    font.pixelSize: 13
                }

                RowLayout {
                    Layout.alignment: Qt.AlignHCenter
                    spacing: 12
                    GlassButton {
                        primary: true
                        text: "打开本地文件"
                        onClicked: fileDialog.open()
                    }
                    GlassButton {
                        text: "粘贴链接播放 (Ctrl+V)"
                        onClicked: playerCtrl.openFromClipboard()
                    }
                }

                ColumnLayout {
                    visible: playerCtrl.recentItems.length > 0
                    Layout.fillWidth: true
                    Layout.topMargin: 8
                    spacing: 6
                    RowLayout {
                        Layout.fillWidth: true
                        Text { text: "最近播放"; color: "#8C9BB0"; font.pixelSize: 12; Layout.fillWidth: true }
                        Text {
                            text: "清空"
                            color: "#7E8DA3"
                            font.pixelSize: 11
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.clearRecent()
                            }
                        }
                    }
                    Repeater {
                        model: playerCtrl.recentItems
                        delegate: Rectangle {
                            Layout.fillWidth: true
                            height: 28
                            radius: 6
                            color: Qt.rgba(1, 1, 1, 0.05)
                            Text {
                                anchors.verticalCenter: parent.verticalCenter
                                anchors.left: parent.left
                                anchors.right: parent.right
                                anchors.margins: 10
                                text: modelData.title
                                color: "#D6DFEB"
                                font.pixelSize: 12
                                elide: Text.ElideMiddle
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: playerCtrl.openStreamOrLink(modelData.source)
                            }
                        }
                    }
                }
                Text {
                    Layout.alignment: Qt.AlignHCenter
                    text: "仅作播放工具 · 请遵守当地法律法规 · 点击右上角「免责」查看许可与声明"
                    color: "#6E7D93"
                    font.pixelSize: 10
                }
            }
        }

        // Minimal Frameless Title Bar
        Rectangle {
            id: titleBar
            anchors.top: parent.top
            anchors.left: parent.left
            anchors.right: parent.right
            height: 44
            color: Qt.rgba(0.04, 0.05, 0.08, win.chromeVisible || !playerCtrl.hasMedia ? 0.68 : 0.0)
            opacity: (win.chromeVisible || !playerCtrl.hasMedia) ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 180 } }

            MouseArea {
                anchors.fill: parent
                onPressed: win.startSystemMove()
                onDoubleClicked: win.visibility = (win.visibility === Window.Maximized ? Window.Windowed : Window.Maximized)
            }

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: 16
                anchors.rightMargin: 10
                spacing: 10

                Image {
                    source: "qrc:/qt/qml/AuraLens/assets/app_icon.png"
                    Layout.preferredWidth: 22
                    Layout.preferredHeight: 22
                    smooth: true
                    mipmap: true
                }
                Text {
                    text: "Aura Lens"
                    color: win.accent
                    font.pixelSize: 13
                    font.bold: true
                }
                Rectangle {
                    visible: playerCtrl.hasMedia
                    radius: 6
                    color: Qt.rgba(1, 1, 1, 0.09)
                    height: 22
                    clip: true
                    Layout.preferredWidth: Math.min(440, titleText.implicitWidth + 16)
                    Layout.maximumWidth: 440
                    Text {
                        id: titleText
                        anchors.fill: parent
                        anchors.leftMargin: 8
                        anchors.rightMargin: 8
                        verticalAlignment: Text.AlignVCenter
                        text: playerCtrl.sourceTitle + "  ·  " + playerCtrl.projectionMode
                        color: "#DCE4EF"
                        font.pixelSize: 11
                        elide: Text.ElideMiddle
                    }
                }
                Item { Layout.fillWidth: true }

                GlassButton {
                    compact: true
                    flat: true
                    text: "免责"
                    onClicked: disclaimerDialog.open = true
                }
                GlassButton {
                    compact: true
                    flat: true
                    text: playerCtrl.alwaysOnTop ? "已置顶" : "置顶"
                    onClicked: playerCtrl.alwaysOnTop = !playerCtrl.alwaysOnTop
                }
                GlassButton { compact: true; flat: true; text: "—"; onClicked: win.showMinimized() }
                GlassButton {
                    compact: true
                    flat: true
                    text: win.visibility === Window.Maximized ? "❐" : "□"
                    onClicked: win.visibility = (win.visibility === Window.Maximized ? Window.Windowed : Window.Maximized)
                }
                GlassButton {
                    compact: true; flat: true; danger: true; text: "×"
                    onClicked: {
                        mpvItem.stop()
                        tinyAsr.stop()
                        webBrowser.closeAndSilence()
                        Qt.quit()
                    }
                }
            }
        }

        // Live Bilingual AI Subtitle Overlay
        Rectangle {
            id: subOverlay
            function formatSubText(raw) {
                if (!playerCtrl.subHidePunctuation || !raw) return raw
                return raw.replace(/[。？！?!，,、：:；;……—–·~“”"‘’'「」『』（）()【】\[\]《》<>]+/g, " ").replace(/\s+/g, " ").trim()
            }
            readonly property bool showOrig: tinyAsr.currentSubtitle.length > 0 && translator.displayMode !== "translated"
            readonly property bool showTrans: translator.enabled && translator.currentTranslation.length > 0
                                              && translator.displayMode !== "original"
                                              && translator.currentTranslation !== tinyAsr.currentSubtitle
            visible: playerCtrl.hasMedia && playerCtrl.aiSubEnabled && (showOrig || showTrans)
            anchors.horizontalCenter: parent.horizontalCenter
            anchors.bottom: bottomDock.opacity > 0.05 ? bottomDock.top : parent.bottom
            anchors.bottomMargin: (bottomDock.opacity > 0.05 ? 12 : 28) + playerCtrl.subBottomMargin
            width: Math.min(parent.width - 120, Math.max(120, subCol.implicitWidth + 32))
            height: subCol.implicitHeight + 16
            radius: 10
            color: Qt.rgba(0.03, 0.04, 0.06, playerCtrl.subBgOpacity)
            border.width: playerCtrl.subBgOpacity > 0.08 ? 1 : 0
            border.color: Qt.rgba(1, 1, 1, 0.10 * playerCtrl.subBgOpacity)

            Column {
                id: subCol
                anchors.centerIn: parent
                spacing: 4
                Text {
                    visible: subOverlay.showOrig
                    anchors.horizontalCenter: parent.horizontalCenter
                    width: Math.min(subOverlay.parent.width - 152, implicitWidth)
                    text: subOverlay.formatSubText(tinyAsr.currentSubtitle)
                    color: playerCtrl.subTextColor
                    font.pixelSize: playerCtrl.subFontSize
                    font.bold: playerCtrl.subBold
                    style: playerCtrl.subBgOpacity < 0.2 ? Text.Outline : Text.Normal
                    styleColor: "#000000"
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.WordWrap
                }
                Text {
                    visible: subOverlay.showTrans
                    anchors.horizontalCenter: parent.horizontalCenter
                    width: Math.min(subOverlay.parent.width - 152, implicitWidth)
                    text: subOverlay.formatSubText(translator.currentTranslation)
                    color: playerCtrl.subTransColor
                    font.pixelSize: Math.max(12, playerCtrl.subFontSize - 2)
                    font.bold: playerCtrl.subBold
                    style: playerCtrl.subBgOpacity < 0.2 ? Text.Outline : Text.Normal
                    styleColor: "#000000"
                    horizontalAlignment: Text.AlignHCenter
                    wrapMode: Text.WordWrap
                }
            }
        }

        // Right Slide-in 4-Tab Inspector Drawer
        InspectorDrawer {
            id: inspector
            anchors.top: titleBar.bottom
            anchors.bottom: bottomDock.top
            anchors.right: parent.right
            anchors.margins: 16
            visible: open
            onRequestOpenFile: fileDialog.open()
            onRequestOpenUrl: (raw) => playerCtrl.openStreamOrLink(raw)
            onRequestDisclaimer: disclaimerDialog.open = true
        }

        // Bottom Floating Capsule Dock
        GlassPanel {
            id: bottomDock
            anchors.horizontalCenter: parent.horizontalCenter
            anchors.bottom: parent.bottom
            anchors.bottomMargin: 20
            width: Math.min(920, parent.width - 48)
            height: 82
            radius: 18
            glassOpacity: 0.78
            visible: opacity > 0.01
            opacity: (win.chromeVisible || !playerCtrl.hasMedia || inspector.open) ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 180 } }

            ColumnLayout {
                anchors.fill: parent
                anchors.leftMargin: 18
                anchors.rightMargin: 18
                anchors.topMargin: 8
                anchors.bottomMargin: 10
                spacing: 6

                RowLayout {
                    Layout.fillWidth: true
                    spacing: 10
                    Text {
                        text: playerCtrl.formatMs(mpvItem.positionMs)
                        color: "#C4CEDB"
                        font.pixelSize: 11
                    }
                    GlassSlider {
                        id: scrubSlider
                        Layout.fillWidth: true
                        from: 0
                        to: Math.max(1, mpvItem.durationMs)
                        value: mpvItem.positionMs
                        onMoved: mpvItem.seekMs(value)
                    }
                    Text {
                        text: playerCtrl.formatMs(mpvItem.durationMs)
                        color: "#8E9CB2"
                        font.pixelSize: 11
                    }
                }

                RowLayout {
                    Layout.fillWidth: true
                    spacing: 8

                    GlassButton {
                        compact: true
                        primary: playerCtrl.hasMedia
                        text: mpvItem.playing ? "暂停" : "播放"
                        enabled: playerCtrl.hasMedia
                        onClicked: mpvItem.togglePlayPause()
                    }
                    GlassButton {
                        compact: true
                        text: "打开"
                        onClicked: fileDialog.open()
                    }
                    Text { text: "音量"; color: "#9AA7BA"; font.pixelSize: 11 }
                    GlassSlider {
                        id: volumeSlider
                        Layout.preferredWidth: 100
                        from: 0; to: 1; value: 0.85
                    }

                    Item { Layout.fillWidth: true }

                    GlassButton {
                        visible: playerCtrl.projectionMode !== "2D" && playerCtrl.stereoMode !== "MONO"
                        compact: true
                        text: playerCtrl.swapEyes ? "右眼" : "左眼"
                        onClicked: {
                            playerCtrl.swapEyes = !playerCtrl.swapEyes
                            playerCtrl.showToast("已切换：" + (playerCtrl.swapEyes ? "右眼" : "左眼") + "画面")
                            win.wakeChrome()
                        }
                    }

                    Repeater {
                        model: [
                            { label: playerCtrl.projectionMode, tab: 0 },
                            { label: playerCtrl.aiSubEnabled ? "AI字幕 ✓" : "AI字幕", tab: 1 },
                            { label: playerCtrl.restoreEngine === "Off" ? "画质修复" : playerCtrl.restoreEngine, tab: 2 },
                            { label: "流/磁力", tab: 3 }
                        ]
                        delegate: Rectangle {
                            height: 28
                            radius: 8
                            implicitWidth: pillText.implicitWidth + 18
                            color: (inspector.open && inspector.currentTab === modelData.tab)
                                   ? Qt.rgba(0.36, 0.88, 0.90, 0.25)
                                   : Qt.rgba(1, 1, 1, 0.08)
                            border.width: 1
                            border.color: (inspector.open && inspector.currentTab === modelData.tab)
                                          ? win.accent : "transparent"
                            Text {
                                id: pillText
                                anchors.centerIn: parent
                                text: modelData.label
                                color: "#E5ECF4"
                                font.pixelSize: 11
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: {
                                    if (inspector.open && inspector.currentTab === modelData.tab) {
                                        inspector.open = false
                                    } else {
                                        inspector.currentTab = modelData.tab
                                        inspector.open = true
                                    }
                                    win.wakeChrome()
                                }
                            }
                        }
                    }
                    GlassButton {
                        compact: true
                        text: win.isFullscreen ? "退出全屏" : "全屏"
                        onClicked: win.toggleFullscreen()
                    }
                }
            }
        }

        // Subtle Status Toast
        GlassPanel {
            id: toastBanner
            anchors.horizontalCenter: parent.horizontalCenter
            anchors.top: titleBar.bottom
            anchors.topMargin: 12
            height: 34
            radius: 10
            width: toastText.implicitWidth + 28
            opacity: 0
            Behavior on opacity { NumberAnimation { duration: 180 } }
            Text {
                id: toastText
                anchors.centerIn: parent
                text: playerCtrl.statusToast
                color: "#EEF4FA"
                font.pixelSize: 12
            }
        }

        // Dark-Glass Disclaimer & Open-Source Notice Overlay
        Rectangle {
            id: disclaimerDialog
            property bool open: false
            visible: open
            anchors.fill: parent
            color: Qt.rgba(0, 0, 0, 0.56)
            z: 50

            MouseArea {
                anchors.fill: parent
                onClicked: disclaimerDialog.open = false
            }

            GlassPanel {
                anchors.centerIn: parent
                width: Math.min(540, parent.width - 64)
                height: Math.min(440, parent.height - 80)
                radius: 18
                glassOpacity: 0.94
                borderOpacity: 0.22

                MouseArea { anchors.fill: parent } // block click-through

                ColumnLayout {
                    anchors.fill: parent
                    anchors.margins: 22
                    spacing: 12

                    RowLayout {
                        Layout.fillWidth: true
                        Text {
                            text: "免责声明与开源许可"
                            color: "#F3F6FA"
                            font.pixelSize: 16
                            font.bold: true
                            Layout.fillWidth: true
                        }
                        GlassButton {
                            compact: true
                            flat: true
                            text: "×"
                            onClicked: disclaimerDialog.open = false
                        }
                    }

                    Rectangle { Layout.fillWidth: true; height: 1; color: Qt.rgba(1, 1, 1, 0.10) }

                    Flickable {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        contentWidth: width
                        contentHeight: discBody.implicitHeight
                        clip: true
                        Text {
                            id: discBody
                            width: parent.width
                            wrapMode: Text.WordWrap
                            color: "#C8D3E1"
                            font.pixelSize: 12
                            lineHeight: 1.45
                            text:
                                "1. 播放工具声明\n" +
                                "Aura Lens 仅为本地及网络视频播放工具，不提供、不存储、不索引任何受版权保护或违规内容。用户所打开的文件与链接（含 HTTP / HTTPS / magnet: / ed2k://）均由用户自行决定并承担法律责任。\n\n" +
                                "2. 在线翻译与隐私提示\n" +
                                "语音识别（TinyASR / tinylid）全程在本地运行。启用在线翻译后，当前字幕文本会被发送至您所选的第三方翻译接口（B站 Index-Translate / Bing / MyMemory / Google / 自定义 API），请勿用于涉密或敏感内容。\n\n" +
                                "3. P2P 网络提示\n" +
                                "如使用 magnet: / ed2k:// 等 P2P 协议，您的公网 IP 地址可能对同节点可见。\n\n" +
                                "4. 开源组件许可\n" +
                                "• Qt 6（LGPL-3.0）\n" +
                                "• libmpv（GPL-2.0+）\n" +
                                "• FFmpeg essentials（GPL/LGPL）\n" +
                                "• TinyASR & tinylid（GPL-3.0-or-later）\n" +
                                "• Silero VAD（MIT）· zlib（Zlib）\n\n" +
                                "5. 匿名统计探针\n" +
                                "如启用统计探针（GA4 Measurement Protocol），仅上报匿名随机 UUID、应用版本、投影模式与功能启用状态，绝不上报文件名、路径、链接或字幕文本；可在下方随时关闭。\n\n" +
                                "6. 无担保声明\n" +
                                "本软件按「原样（AS IS）」提供，不对适用性、稳定性或第三方接口可用性作任何明示或默示担保。"
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        CheckBox {
                            text: "允许匿名统计（" + analytics.statusText + "）"
                            checked: analytics.enabled
                            onToggled: analytics.enabled = checked
                            palette.windowText: "#C8D3E1"
                        }
                        Item { Layout.fillWidth: true }
                        GlassButton {
                            primary: true
                            compact: true
                            text: "我已了解"
                            onClicked: disclaimerDialog.open = false
                        }
                    }
                }
            }
        }

        // Native frameless window resize handles (8 edges & corners)
        Item {
            anchors.fill: parent
            visible: win.visibility === Window.Windowed
            readonly property int grip: 6

            MouseArea { // Left
                anchors { left: parent.left; top: parent.top; bottom: parent.bottom; topMargin: parent.grip; bottomMargin: parent.grip }
                width: parent.grip; cursorShape: Qt.SizeHorCursor
                onPressed: win.startSystemResize(Qt.LeftEdge)
            }
            MouseArea { // Right
                anchors { right: parent.right; top: parent.top; bottom: parent.bottom; topMargin: parent.grip; bottomMargin: parent.grip }
                width: parent.grip; cursorShape: Qt.SizeHorCursor
                onPressed: win.startSystemResize(Qt.RightEdge)
            }
            MouseArea { // Top
                anchors { top: parent.top; left: parent.left; right: parent.right; leftMargin: parent.grip; rightMargin: parent.grip }
                height: parent.grip; cursorShape: Qt.SizeVerCursor
                onPressed: win.startSystemResize(Qt.TopEdge)
            }
            MouseArea { // Bottom
                anchors { bottom: parent.bottom; left: parent.left; right: parent.right; leftMargin: parent.grip; rightMargin: parent.grip }
                height: parent.grip; cursorShape: Qt.SizeVerCursor
                onPressed: win.startSystemResize(Qt.BottomEdge)
            }
            MouseArea { // Top-Left
                anchors { left: parent.left; top: parent.top }
                width: parent.grip * 2; height: parent.grip * 2; cursorShape: Qt.SizeFDiagCursor
                onPressed: win.startSystemResize(Qt.TopEdge | Qt.LeftEdge)
            }
            MouseArea { // Top-Right
                anchors { right: parent.right; top: parent.top }
                width: parent.grip * 2; height: parent.grip * 2; cursorShape: Qt.SizeBDiagCursor
                onPressed: win.startSystemResize(Qt.TopEdge | Qt.RightEdge)
            }
            MouseArea { // Bottom-Left
                anchors { left: parent.left; bottom: parent.bottom }
                width: parent.grip * 2; height: parent.grip * 2; cursorShape: Qt.SizeBDiagCursor
                onPressed: win.startSystemResize(Qt.BottomEdge | Qt.LeftEdge)
            }
            MouseArea { // Bottom-Right
                anchors { right: parent.right; bottom: parent.bottom }
                width: parent.grip * 2; height: parent.grip * 2; cursorShape: Qt.SizeFDiagCursor
                onPressed: win.startSystemResize(Qt.BottomEdge | Qt.RightEdge)
            }
        }
    }
}
