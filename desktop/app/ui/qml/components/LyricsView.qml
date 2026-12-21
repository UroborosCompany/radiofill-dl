import QtQuick
import QtQuick.Controls

// Текст песни «как в Aurora» (этап 4): занимает центральную часть окна.
// Время считается здесь: позиция плеера с плавной интерполяцией между её обновлениями (раз в 250 мс),
// у радио — секунды с момента смены названия в эфире. Плюс сдвиг (Lyrics.offset).
Item {
    id: lv
    signal closeRequested()
    signal openSearch()

    readonly property var lines: Lyrics.lines
    readonly property bool synced: Lyrics.hasLyrics && Lyrics.synced
    readonly property bool timeKnown: Lyrics.timeKnown
    readonly property string mode: Settings.lyricsMode === "lines" ? "lines" : "words"
    readonly property int fontSize: Math.max(18, Math.min(48, Settings.lyricsFontSize))
    readonly property bool canClick: synced && (Player.isTrack ? Player.canSeek : true)

    property real now: 0          // время в тексте, с
    property int curIdx: -1
    property double pauseUntil: 0 // автослежение приостановлено до (мс)
    readonly property bool paused: pauseUntil > 0

    // ---------- время ----------
    property real basePos: 0
    property double baseAt: 0
    Connections {
        target: Player
        function onPositionChanged() { lv.basePos = Player.position; lv.baseAt = Date.now() }
    }
    function lyricTime() {
        if (Player.isTrack) {
            var t = basePos
            if (Player.state === "playing" && baseAt > 0) t += Math.min(0.8, (Date.now() - baseAt) / 1000)
            return t + Lyrics.offset
        }
        return (Date.now() - Player.songStartedAt) / 1000 + Lyrics.offset
    }
    function radioElapsed() { return (Date.now() - Player.songStartedAt) / 1000 }
    function findLine(t) {
        var a = lines, lo = 0, hi = a.length - 1, idx = -1
        while (lo <= hi) {
            var mid = (lo + hi) >> 1
            if (a[mid].t <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        return idx
    }
    function tick() {
        if (!synced || !timeKnown) { if (curIdx !== -1) curIdx = -1; return }
        now = lyricTime()
        var i = findLine(now)
        if (i !== curIdx) {
            curIdx = i
            if (!paused) centerOn(i, true)
        }
        if (paused && Date.now() >= pauseUntil) { pauseUntil = 0; centerOn(curIdx, true) }
    }
    FrameAnimation {
        running: lv.visible && lv.synced && (lv.timeKnown || lv.paused)
        onTriggered: lv.tick()
    }
    onVisibleChanged: if (visible) { Lyrics.ensureLoaded(); Qt.callLater(lv.recenter) }
    onLinesChanged: { curIdx = -1; pauseUntil = 0; flick.contentY = 0; Qt.callLater(lv.recenter) }
    onFontSizeChanged: Qt.callLater(lv.recenter)

    function recenter() {
        if (!synced) return
        if (timeKnown) { now = lyricTime(); curIdx = findLine(now) }
        centerOn(curIdx, false)
    }
    function centerOn(idx, animate) {
        var it = idx >= 0 ? rep.itemAt(idx) : null
        var target = it ? col.y + it.y + it.height / 2 - flick.height * 0.42 : 0
        target = Math.max(0, Math.min(target, flick.contentHeight - flick.height))
        if (!animate) { followAnim.stop(); lv.settingY = true; flick.contentY = target; lv.settingY = false; return }
        followAnim.stop()
        followAnim.from = flick.contentY
        followAnim.to = target
        followAnim.start()
    }
    property bool settingY: false
    function userScrolled() {
        if (!synced) return
        followAnim.stop()
        pauseUntil = Date.now() + 4000
    }
    function backToCurrent() { pauseUntil = 0; centerOn(curIdx, true) }
    function clickLine(i) {
        var ln = lines[i]
        if (!ln) return
        if (Player.isTrack) {
            if (Player.canSeek) Player.seek(Math.max(0, ln.t - Lyrics.offset + 0.02))
        } else {
            Lyrics.syncLine(i, radioElapsed())
        }
        pauseUntil = 0
        curIdx = i
        centerOn(i, true)
    }
    function fmtOffset(v) {
        var s = (Math.round(v * 10) / 10).toFixed(1).replace(".", ",")
        return (v > 0.04 ? "+" : "") + (Math.abs(v) < 0.05 ? "0,0" : s) + qsTr(" с")
    }

    // ---------- фон: размытая обложка ----------
    readonly property string coverUrl: {
        var u = Player.isTrack ? (Player.track.cover || Player.track.thumb || "") : (Player.station.favicon || "")
        if (/(googleusercontent|ggpht)\.com/.test(u)) u = u.replace(/=[^=\/]*$/, "") + "=w60-h60-l90-rj"
        return u
    }
    Item {
        anchors.fill: parent
        clip: true
        visible: Settings.lyricsBlurCover && lv.coverUrl !== ""
        // маленькая картинка, растянутая с билинейной фильтрацией, — дешёвое и мягкое «размытие»
        Image {
            id: bgImg
            anchors.centerIn: parent
            width: Math.max(parent.width, parent.height) * 1.3
            height: width
            source: lv.coverUrl
            sourceSize: Qt.size(8, 8)
            fillMode: Image.PreserveAspectCrop
            smooth: true
            asynchronous: true
            cache: true
            opacity: status === Image.Ready ? (Theme.isDark ? 0.42 : 0.30) : 0
            Behavior on opacity { NumberAnimation { duration: 400 } }
        }
    }
    Rectangle {
        anchors.fill: parent
        gradient: Gradient {
            GradientStop { position: 0; color: Theme.isDark ? "#0D000000" : "#33FFFFFF" }
            GradientStop { position: 1; color: Theme.isDark ? "#4D000000" : "#0A000000" }
        }
    }

    // ---------- заголовок ----------
    Item {
        id: head
        anchors { left: parent.left; right: parent.right; top: parent.top }
        height: 70
        Column {
            anchors { left: parent.left; leftMargin: 26; right: tools.left; rightMargin: 16; verticalCenter: parent.verticalCenter }
            spacing: 2
            Text {
                width: parent.width
                text: Lyrics.title || (Player.isTrack ? (Player.track.title || "") : (Player.station.name || qsTr("Текст песни")))
                color: Theme.text
                font.pixelSize: 16
                font.weight: Font.Bold
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                text: [Lyrics.artist, Lyrics.isRadio ? (Player.station.name || "") : "",
                       Lyrics.sourceText ? qsTr("текст: ") + Lyrics.sourceText : ""].filter(function (x) { return !!x }).join(" · ")
                color: Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }
        }
        Row {
            id: tools
            anchors { right: parent.right; rightMargin: 18; verticalCenter: parent.verticalCenter }
            spacing: 10
            Segmented {
                anchors.verticalCenter: parent.verticalCenter
                objectName: "lyricsModes"
                options: [{ value: "lines", label: qsTr("Построчно") }, { value: "words", label: qsTr("По словам") },
                          { value: "vocals", label: qsTr("За голосом") }]
                value: Settings.lyricsMode === "vocals" ? "vocals" : lv.mode
                onPicked: (v) => Settings.lyricsMode = v
            }
            Row {
                anchors.verticalCenter: parent.verticalCenter
                spacing: 4
                visible: lv.synced
                Text { anchors.verticalCenter: parent.verticalCenter; text: qsTr("Сдвиг"); color: Theme.text2; font.pixelSize: 12; rightPadding: 2 }
                SmallButton { text: "−0,5"; tip: qsTr("Текст раньше на 0,5 с"); onClicked: Lyrics.nudgeOffset(-0.5) }
                Text {
                    id: offText
                    anchors.verticalCenter: parent.verticalCenter
                    width: 48
                    horizontalAlignment: Text.AlignHCenter
                    text: lv.fmtOffset(Lyrics.offset)
                    color: Math.abs(Lyrics.offset) >= 0.05 ? Theme.text : Theme.text2
                    font.pixelSize: 12
                    font.weight: Font.DemiBold
                    MouseArea {
                        id: offArea
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onDoubleClicked: Lyrics.resetOffset()
                        AppToolTip { visible: offArea.containsMouse; delay: 500
                                     text: Lyrics.isRadio ? qsTr("Сдвиг для этой станции. Двойной щелчок — сбросить")
                                                          : qsTr("Сдвиг запоминается для трека. Двойной щелчок — сбросить") }
                    }
                }
                SmallButton { text: "+0,5"; tip: qsTr("Текст позже на 0,5 с"); onClicked: Lyrics.nudgeOffset(0.5) }
            }
            Row {
                anchors.verticalCenter: parent.verticalCenter
                spacing: 4
                visible: Lyrics.hasLyrics
                SmallButton { text: "A−"; tip: qsTr("Мельче"); onClicked: Settings.lyricsFontSize = Math.max(18, lv.fontSize - 2) }
                SmallButton { text: "A+"; tip: qsTr("Крупнее"); onClicked: Settings.lyricsFontSize = Math.min(48, lv.fontSize + 2) }
            }
            IconButton {
                id: moreBtn
                anchors.verticalCenter: parent.verticalCenter
                icon: "more"
                tip: qsTr("Ещё")
                onClicked: moreMenu.popup(moreBtn, moreBtn.width - moreMenu.width, moreBtn.height + 4)
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "close"
                tip: qsTr("Закрыть текст (L, Esc)")
                onClicked: lv.closeRequested()
            }
        }
        Rectangle { anchors.bottom: parent.bottom; width: parent.width; height: 1; color: Theme.line }
    }
    Menu {
        id: moreMenu
        padding: 6
        background: Rectangle { implicitWidth: 260; color: Theme.popup; radius: 10; border.color: Theme.line }
        delegate: MenuEntry {}
        Action { text: qsTr("Найти текст вручную…"); onTriggered: lv.openSearch() }
        Action { text: qsTr("Открыть свой файл .lrc…"); onTriggered: Lyrics.loadFile() }
        Action { text: qsTr("Искать заново"); enabled: Lyrics.status !== "nosong"; onTriggered: Lyrics.forget() }
        Action { text: Settings.lyricsBlurCover ? qsTr("Фон: убрать размытую обложку") : qsTr("Фон: размытая обложка")
                 onTriggered: Settings.lyricsBlurCover = !Settings.lyricsBlurCover }
    }

    // ---------- подсказка ----------
    Text {
        id: hint
        anchors { left: parent.left; right: parent.right; top: head.bottom; leftMargin: 26; rightMargin: 26; topMargin: 10 }
        visible: Lyrics.hasLyrics && !Lyrics.instrumental
        wrapMode: Text.WordWrap
        color: Theme.text2
        font.pixelSize: 12
        text: {
            if (!lv.synced) return qsTr("Текст без отметок времени — прокручивайте его колесом мыши.")
            if (!Lyrics.isRadio) return Player.canSeek
                ? qsTr("Нажмите на строку, чтобы перемотать к ней. Прокрутите текст колесом мыши: автослежение вернётся через 4 секунды.")
                : qsTr("Прокрутите текст колесом мыши: автослежение вернётся через 4 секунды.")
            if (Player.songRecognized) return qsTr("Песня узнана по звуку — известно, на какой секунде она идёт, поэтому текст идёт точно. Если всё же спешит или отстаёт — нажмите на строку, которую поют сейчас.")
            if (!lv.timeKnown) return qsTr("Мы подключились посреди песни, и её начало неизвестно. Нажмите на строку, которую поют сейчас, — текст пойдёт синхронно.")
            if (!Player.songStartKnown) return qsTr("Текст идёт по вашей отметке. Если отстаёт или спешит — нажмите на строку, которую поют сейчас, ещё раз.")
            return qsTr("Радио: время песни оценивается по моменту смены названия в эфире. Если текст отстаёт или спешит, нажмите на строку, которую поют сейчас, — поправка запомнится для этой станции.")
        }
    }

    // ---------- «За голосом»: состояние анализа ----------
    Rectangle {
        id: vbar
        objectName: "vocalsBar"
        readonly property string st: Lyrics.vocalsState
        visible: Settings.lyricsMode === "vocals" && Lyrics.vocalsText !== "" && Lyrics.hasLyrics
        anchors { left: parent.left; top: hint.visible ? hint.bottom : head.bottom; leftMargin: 26; topMargin: 8 }
        width: Math.min(parent.width - 52, vrow.implicitWidth + 24)
        height: visible ? 34 : 0
        radius: 17
        color: Theme.card
        border.color: Theme.line
        clip: true
        // полоса прогресса анализа
        Rectangle {
            visible: vbar.st === "work" || vbar.st === "installing"
            anchors { left: parent.left; top: parent.top; bottom: parent.bottom }
            width: parent.width * Lyrics.vocalsProgress
            radius: parent.radius
            color: Theme.hl
            Behavior on width { NumberAnimation { duration: 200 } }
        }
        Row {
            id: vrow
            anchors { left: parent.left; leftMargin: 12; verticalCenter: parent.verticalCenter }
            spacing: 8
            Spinner { anchors.verticalCenter: parent.verticalCenter; visible: vbar.st === "work" || vbar.st === "installing"; size: 14; color: Theme.text2 }
            Icon {
                anchors.verticalCenter: parent.verticalCenter
                visible: !(vbar.st === "work" || vbar.st === "installing")
                name: vbar.st === "ready" ? "mic" : vbar.st === "error" || vbar.st === "weak" ? "alert" : "mic"
                size: 14
                color: vbar.st === "ready" ? Theme.text : Theme.text2
            }
            Text {
                anchors.verticalCenter: parent.verticalCenter
                text: Lyrics.vocalsText
                color: vbar.st === "ready" ? Theme.text : Theme.text2
                font.pixelSize: 12
                width: Math.min(implicitWidth, lv.width - 52 - 24 - 40 - (vbtn.visible ? vbtn.width + 8 : 0))
                elide: Text.ElideRight
            }
            SmallButton {
                id: vbtn
                anchors.verticalCenter: parent.verticalCenter
                objectName: "vocalsAction"
                visible: vbar.st === "missing" || vbar.st === "error" || vbar.st === "idle"
                text: vbar.st === "missing" ? qsTr("Установить") : vbar.st === "idle" ? qsTr("Начать") : qsTr("Повторить")
                onClicked: vbar.st === "missing" ? Lyrics.installVocals() : Lyrics.retryVocals()
            }
        }
    }

    // ---------- синхронный текст ----------
    FontMetrics { id: fm; font.pixelSize: lv.fontSize; font.weight: Font.Bold; font.family: App.fontFamily }

    Flickable {
        id: flick
        objectName: "lyricsFlick"
        anchors { left: parent.left; right: parent.right; top: vbar.visible ? vbar.bottom : (hint.visible ? hint.bottom : head.bottom); bottom: parent.bottom; topMargin: 4 }
        visible: lv.synced
        clip: true
        contentWidth: width
        contentHeight: col.height + col.y * 2
        boundsBehavior: Flickable.StopAtBounds
        flickableDirection: Flickable.VerticalFlick
        onMovementStarted: lv.userScrolled()
        onContentYChanged: if (!followAnim.running && !lv.settingY && (moving || dragging)) lv.userScrolled()
        WheelHandler {
            // колесо прокручивает текст и приостанавливает автослежение
            acceptedDevices: PointerDevice.Mouse | PointerDevice.TouchPad
            target: null
            onWheel: (ev) => {
                lv.userScrolled()
                var dy = ev.angleDelta.y !== 0 ? ev.angleDelta.y : ev.pixelDelta.y
                flick.contentY = Math.max(0, Math.min(flick.contentHeight - flick.height, flick.contentY - dy * 0.9))
            }
        }
        NumberAnimation {
            id: followAnim
            target: flick
            property: "contentY"
            duration: 520
            easing.type: Easing.OutCubic
        }

        Column {
            id: col
            x: 48
            // при синхронном показе текущая строка держится чуть выше середины; если позиция неизвестна
            // (радио, подключились посреди песни) — текст начинается сверху, как обычный
            y: lv.timeKnown ? flick.height * 0.42 : 24
            width: flick.width - 96
            spacing: Math.round(lv.fontSize * 0.45)
            Repeater {
                id: rep
                model: lv.synced ? lv.lines : []
                delegate: Item {
                    id: lineItem
                    required property var modelData
                    required property int index
                    readonly property bool isCur: index === lv.curIdx
                    readonly property bool isPast: lv.timeKnown && lv.curIdx >= 0 && index < lv.curIdx
                    readonly property bool gap: !!modelData.gap
                    width: col.width
                    height: flow.height
                    // плавное затухание у верхнего и нижнего края
                    readonly property real edge: {
                        var top = col.y + y - flick.contentY
                        var bottom = flick.height - (top + height)
                        var f = Math.min(top, bottom) / (flick.height * 0.16)
                        return Math.max(0.0, Math.min(1.0, f))
                    }
                    opacity: 0.15 + 0.85 * edge

                    Flow {
                        id: flow
                        width: parent.width
                        spacing: fm.advanceWidth(" ")
                        transformOrigin: Item.Left
                        scale: lineItem.isCur ? 1.05 : 1.0
                        Behavior on scale { NumberAnimation { duration: 350; easing.type: Easing.OutCubic } }
                        Repeater {
                            model: lineItem.gap ? [{ text: "• • •", t: lineItem.modelData.t, end: lineItem.modelData.end }]
                                                : lineItem.modelData.words
                            delegate: Item {
                                id: w
                                required property var modelData
                                width: base.implicitWidth
                                height: base.implicitHeight
                                // пропуск «• • •» мерцает, пока длится проигрыш
                                SequentialAnimation on opacity {
                                    running: lineItem.gap && lineItem.isCur
                                    loops: Animation.Infinite
                                    onRunningChanged: if (!running) w.opacity = 1
                                    NumberAnimation { to: 0.3; duration: 600 }
                                    NumberAnimation { to: 1.0; duration: 600 }
                                }
                                // доля заливки слова: только у текущей строки зависит от времени
                                readonly property real fill: {
                                    if (!lineItem.isCur || lineItem.gap) return 0
                                    if (lv.mode === "lines") return 1
                                    var d = Math.max(0.05, modelData.end - modelData.t)
                                    return Math.max(0, Math.min(1, (lv.now - modelData.t) / d))
                                }
                                Text {
                                    id: base
                                    text: w.modelData.text.trim()
                                    font.pixelSize: lineItem.gap ? lv.fontSize * 0.85 : lv.fontSize
                                    font.weight: Font.Bold
                                    font.letterSpacing: lineItem.gap ? 4 : 0
                                    // прошедшие строки — приглушены, будущие — полупрозрачны,
                                    // у текущей незалитая часть — ещё прозрачнее, чтобы заливка была заметна
                                    color: !lv.timeKnown ? Theme.text2
                                         : lineItem.isCur ? (lv.mode === "lines" ? Theme.text : Theme.dim)
                                         : Theme.text
                                    opacity: !lv.timeKnown || lineItem.isCur ? 1 : lineItem.isPast ? 0.3 : 0.5
                                    lineHeight: 1.12
                                }
                                Item {
                                    width: Math.round(base.width * w.fill)
                                    height: base.height
                                    clip: true
                                    visible: w.fill > 0
                                    Text {
                                        text: base.text
                                        font: base.font
                                        lineHeight: base.lineHeight
                                        color: Theme.text
                                    }
                                }
                            }
                        }
                    }
                    MouseArea {
                        id: lineArea
                        anchors.fill: parent
                        hoverEnabled: true
                        enabled: lv.canClick
                        cursorShape: lv.canClick ? Qt.PointingHandCursor : Qt.ArrowCursor
                        onClicked: lv.clickLine(lineItem.index)
                    }
                    Rectangle {
                        // подсветка строки под мышью
                        anchors { fill: parent; margins: -6; leftMargin: -14; rightMargin: -14 }
                        z: -1
                        radius: 10
                        color: Theme.hl
                        visible: lineArea.containsMouse && lv.canClick && !lineItem.isCur
                    }
                }
            }
        }
    }

    // ---------- простой текст (без времени) ----------
    Flickable {
        id: plainFlick
        anchors { left: parent.left; right: parent.right; top: hint.visible ? hint.bottom : head.bottom; bottom: parent.bottom; topMargin: 8 }
        visible: Lyrics.hasLyrics && !lv.synced && !Lyrics.instrumental
        clip: true
        contentWidth: width
        contentHeight: plainText.height + 80
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
        Text {
            id: plainText
            x: 48
            y: 24
            width: plainFlick.width - 96
            text: Lyrics.plainText
            wrapMode: Text.WordWrap
            color: Theme.text
            font.pixelSize: Math.round(lv.fontSize * 0.8)
            font.weight: Font.DemiBold
            lineHeight: 1.35
        }
    }

    // ---------- «к текущей строке» ----------
    PillButton {
        anchors { horizontalCenter: parent.horizontalCenter; bottom: parent.bottom; bottomMargin: 20 }
        visible: lv.synced && lv.paused && lv.timeKnown
        text: qsTr("↓ К текущей строке")
        primary: true
        onClicked: lv.backToCurrent()
    }

    // ---------- состояния: ищем / не найдено / ошибка ----------
    Column {
        anchors.centerIn: parent
        anchors.verticalCenterOffset: 20
        width: Math.min(parent.width - 80, 460)
        spacing: 10
        visible: !Lyrics.hasLyrics || Lyrics.instrumental
        Spinner { anchors.horizontalCenter: parent.horizontalCenter; visible: Lyrics.status === "loading" || Lyrics.status === "idle" }
        Text {
            width: parent.width
            horizontalAlignment: Text.AlignHCenter
            wrapMode: Text.WordWrap
            text: Lyrics.instrumental ? qsTr("Инструментальная композиция ♪")
                  : Lyrics.status === "idle" ? qsTr("Ищем текст…") : Lyrics.statusText
            color: Theme.text
            font.pixelSize: 18
            font.weight: Font.Bold
        }
        Text {
            width: parent.width
            horizontalAlignment: Text.AlignHCenter
            wrapMode: Text.WordWrap
            visible: text !== ""
            text: Lyrics.status === "notfound" ? qsTr("Источники: LRCLIB, YouTube Music. Можно найти вариант вручную или открыть свой файл .lrc.")
                  : Lyrics.status === "error" ? qsTr("Проверьте интернет и попробуйте ещё раз.")
                  : Lyrics.status === "nosong" && Player.hasMedia && !Player.isTrack ? qsTr("Текст появится, когда станция сообщит название песни.")
                  : Lyrics.instrumental ? qsTr("В базе LRCLIB эта запись отмечена как композиция без слов.") : ""
            color: Theme.text2
            font.pixelSize: 13
        }
        Row {
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 8
            topPadding: 8
            visible: Lyrics.status === "notfound" || Lyrics.status === "error" || Lyrics.instrumental
            PillButton { text: qsTr("Найти вручную…"); primary: true; onClicked: lv.openSearch() }
            PillButton { text: qsTr("Открыть .lrc…"); onClicked: Lyrics.loadFile() }
            PillButton { text: qsTr("Повторить"); visible: Lyrics.status === "error"; onClicked: Lyrics.retry() }
        }
    }
}
