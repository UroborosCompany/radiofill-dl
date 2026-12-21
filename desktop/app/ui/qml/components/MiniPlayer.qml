import QtQuick
import QtQuick.Controls
import QtQuick.Window

// Мини-плеер (этап 5.3): карточка 380×110 или полоска 320×48 поверх остальных окон.
// Перетаскивается мышью, колесо — громкость (Shift ±5 %, Ctrl ±0,5 %), двойной клик — вернуться в главное окно.
Window {
    id: mini
    objectName: "miniPlayer"
    transientParent: null
    title: qsTr("RadioFill DL — мини-плеер")
    flags: Qt.Tool | Qt.FramelessWindowHint | (Mini.onTop ? Qt.WindowStaysOnTopHint : 0)
    color: "transparent"
    visible: Mini.active
    readonly property bool compact: Mini.compact
    width: compact ? Mini.stripWidth : Mini.cardWidth
    height: compact ? Mini.stripHeight : Mini.cardHeight

    readonly property bool yt: Player.isTrack
    readonly property var st: Player.station
    readonly property var tr: Player.track
    readonly property string titleText: yt ? (tr.title || "") : (Player.hasSong ? Player.songTitle : (st.name || "RadioFill DL"))
    readonly property string subText: {
        if (Player.statusText) return Player.statusText
        if (yt) return tr.artist || ""
        if (Player.hasSong) return [Player.songArtist, st.name].filter(function (x) { return !!x }).join(" · ")
        return Player.hasStation ? qsTr("Радио") : qsTr("Ничего не играет")
    }
    property real _acc: 0
    property bool placed: false

    function place() {
        var sx = Mini.savedX, sy = Mini.savedY
        var scr = mini.screen
        var ax = scr ? scr.virtualX : 0, ay = scr ? scr.virtualY : 0
        var aw = scr ? scr.desktopAvailableWidth : 1280, ah = scr ? scr.desktopAvailableHeight : 800
        if (!placed && sx >= 0 && sy >= 0) {
            x = sx; y = sy
        } else if (!placed) {
            x = ax + aw - Mini.cardWidth - 24
            y = ay + ah - Mini.cardHeight - 24
        }
        placed = true
    }
    onVisibleChanged: if (visible) { place(); raise() }
    onClosing: (close) => { close.accepted = false; Mini.requestClose() }   // Alt+F4
    onFlagsChanged: if (Mini.active) Qt.callLater(function () { mini.show(); mini.raise() })
    onXChanged: saveTimer.restart()
    onYChanged: saveTimer.restart()
    Timer { id: saveTimer; interval: 600; onTriggered: if (mini.visible) Mini.savePos(mini.x, mini.y) }

    function wheel(w) {
        var d = w.angleDelta.y !== 0 ? w.angleDelta.y : w.angleDelta.x
        if (w.inverted) d = -d
        _acc += d
        var steps = _acc > 0 ? Math.floor(_acc / 120) : Math.ceil(_acc / 120)
        if (steps === 0 && Math.abs(d) >= 120) steps = d > 0 ? 1 : -1
        if (steps !== 0) {
            _acc -= steps * 120
            var k = (w.modifiers & Qt.ShiftModifier) ? 5 : (w.modifiers & Qt.ControlModifier) ? 0.5 : 1
            Player.stepVolume(steps * k)
            volTip.restart()
        }
        w.accepted = true
    }
    function fmtVol(v) {
        var r = Math.round(v * 10) / 10
        return (r % 1 === 0 ? r.toFixed(0) : r.toFixed(1).replace(".", ",")) + " %"
    }

    Shortcut { sequence: "Space"; onActivated: Player.toggle() }
    Shortcut { sequence: "Escape"; onActivated: Mini.close() }

    Rectangle {
        id: frame
        anchors.fill: parent
        radius: mini.compact ? 10 : 14
        border.color: Theme.line
        clip: true
        gradient: Gradient {
            GradientStop { position: 0; color: Theme.bg1 }
            GradientStop { position: 1; color: Theme.bar }
        }

        // перетаскивание, двойной клик, колесо — по всей площади (кнопки лежат выше)
        MouseArea {
            id: drag
            anchors.fill: parent
            acceptedButtons: Qt.LeftButton
            hoverEnabled: true
            property point p0
            property bool moving: false
            onPressed: (m) => { p0 = Qt.point(m.x, m.y); moving = false }
            onPositionChanged: (m) => {
                if (pressed && !moving && (Math.abs(m.x - p0.x) > 3 || Math.abs(m.y - p0.y) > 3)) {
                    moving = true
                    mini.startSystemMove()
                }
            }
            onDoubleClicked: Mini.close()
            onWheel: (w) => mini.wheel(w)
        }
        readonly property bool hot: drag.containsMouse || topBtns.hovered

        // ---------- обложка ----------
        Item {
            id: art
            x: mini.compact ? 6 : 12
            anchors.verticalCenter: parent.verticalCenter
            width: mini.compact ? 36 : 86
            height: width
            Cover {
                anchors.fill: parent
                visible: mini.yt
                radius: mini.compact ? 5 : 8
                source: mini.tr.thumb || ""
            }
            StationArt {
                anchors.fill: parent
                visible: !mini.yt
                radius: mini.compact ? 5 : 8
                name: mini.st.name || ""
                favicon: mini.st.favicon || ""
            }
        }

        // ---------- карточка ----------
        Item {
            visible: !mini.compact
            anchors { left: art.right; leftMargin: 12; right: parent.right; rightMargin: 10; top: parent.top; bottom: parent.bottom }
            Column {
                id: texts
                anchors { left: parent.left; right: parent.right; rightMargin: 100; top: parent.top; topMargin: 14 }
                spacing: 2
                Text {
                    width: parent.width
                    text: mini.titleText
                    color: Theme.text
                    font.pixelSize: 14
                    font.weight: Font.DemiBold
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    text: mini.subText
                    color: Player.state === "error" ? Theme.red : Theme.text2
                    font.pixelSize: 12
                    elide: Text.ElideRight
                }
            }
            Row {
                id: ctl
                anchors { left: parent.left; leftMargin: -6; bottom: parent.bottom; bottomMargin: 10 }
                spacing: 2
                IconButton {
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "prev"; iconSize: 16
                    enabled: Player.hasPrev
                    tip: mini.yt ? qsTr("Предыдущий") : qsTr("Предыдущая станция из «Мои станции»")
                    onClicked: Player.prev()
                    onWheel: (w) => mini.wheel(w)
                }
                Rectangle {
                    width: 34; height: 34; radius: 17
                    anchors.verticalCenter: parent.verticalCenter
                    color: Theme.btn
                    opacity: Player.hasMedia ? 1 : 0.5
                    scale: pa.pressed ? 0.94 : pa.containsMouse ? 1.06 : 1
                    Behavior on scale { NumberAnimation { duration: 90 } }
                    Icon {
                        anchors.centerIn: parent
                        anchors.horizontalCenterOffset: Player.isPlaying ? 0 : 1
                        visible: !Player.isBusy
                        name: Player.isPlaying ? "pause" : "play"
                        size: 15
                        color: Theme.btnIcon
                    }
                    Spinner { anchors.centerIn: parent; visible: Player.isBusy; color: Theme.btnIcon; size: 16 }
                    MouseArea {
                        id: pa
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: (Player.isPlaying || Player.state === "paused") ? Player.toggle() : Player.playLast()
                        onWheel: (w) => mini.wheel(w)
                    }
                }
                IconButton {
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "next"; iconSize: 16
                    enabled: Player.hasNext
                    tip: mini.yt ? qsTr("Следующий") : qsTr("Следующая станция из «Мои станции»")
                    onClicked: Player.next()
                    onWheel: (w) => mini.wheel(w)
                }
                Item { width: 4; height: 1 }
                IconButton {
                    anchors.verticalCenter: parent.verticalCenter
                    visible: !mini.yt
                    icon: Heard.currentStarred ? "starFill" : "star"
                    iconSize: 16
                    iconColor: Heard.currentStarred ? Theme.text : (hovered ? Theme.text : Theme.text2)
                    enabled: Player.hasSong
                    tip: Heard.currentStarred ? qsTr("Убрать из «Услышано на радио»") : qsTr("Отметить песню (Услышано на радио)")
                    onClicked: Heard.toggleCurrent()
                    onWheel: (w) => mini.wheel(w)
                }
                IconButton {
                    anchors.verticalCenter: parent.verticalCenter
                    visible: mini.yt && !mini.tr.local
                    icon: Player.isLiked ? "heartFill" : "heart"
                    iconSize: 16
                    iconColor: Player.isLiked ? Theme.fill2 : (hovered ? Theme.text : Theme.text2)
                    tip: Player.isLiked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»")
                    onClicked: Player.toggleLike()
                    onWheel: (w) => mini.wheel(w)
                }
            }
            // громкость: число справа внизу, ярче при прокрутке
            Text {
                anchors { right: parent.right; rightMargin: 4; verticalCenter: ctl.verticalCenter }
                text: (Player.muted ? qsTr("без звука") : mini.fmtVol(Player.volume))
                color: volTip.running ? Theme.text : Theme.dim
                font.pixelSize: volTip.running ? 13 : 11
                font.weight: volTip.running ? Font.DemiBold : Font.Normal
                font.features: { "tnum": 1 }
                Behavior on font.pixelSize { NumberAnimation { duration: 90 } }
            }
        }

        // ---------- полоска ----------
        Item {
            visible: mini.compact
            anchors { left: art.right; leftMargin: 8; right: parent.right; rightMargin: 4; top: parent.top; bottom: parent.bottom }
            Column {
                anchors { left: parent.left; right: stripCtl.left; rightMargin: 4; verticalCenter: parent.verticalCenter }
                spacing: 0
                Text {
                    width: parent.width
                    text: volTip.running ? qsTr("Громкость ") + mini.fmtVol(Player.volume) : mini.titleText
                    color: Theme.text
                    font.pixelSize: 12
                    font.weight: Font.DemiBold
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    text: mini.subText
                    color: Theme.text2
                    font.pixelSize: 11
                    elide: Text.ElideRight
                }
            }
            Row {
                id: stripCtl
                anchors { right: parent.right; verticalCenter: parent.verticalCenter }
                spacing: 0
                IconButton { icon: "prev"; iconSize: 14; enabled: Player.hasPrev; onClicked: Player.prev()
                             anchors.verticalCenter: parent.verticalCenter; onWheel: (w) => mini.wheel(w) }
                IconButton {
                    anchors.verticalCenter: parent.verticalCenter
                    icon: Player.isPlaying ? "pause" : "play"; iconSize: 16
                    enabled: Player.hasMedia
                    onClicked: (Player.isPlaying || Player.state === "paused") ? Player.toggle() : Player.playLast()
                    onWheel: (w) => mini.wheel(w)
                }
                IconButton { icon: "next"; iconSize: 14; enabled: Player.hasNext; onClicked: Player.next()
                             anchors.verticalCenter: parent.verticalCenter; onWheel: (w) => mini.wheel(w) }
                IconButton { icon: "chevronDown"; iconSize: 14; tip: qsTr("Развернуть карточку"); onClicked: Mini.setCompact(false)
                             anchors.verticalCenter: parent.verticalCenter }
                IconButton { icon: "close"; iconSize: 12; onClicked: Mini.requestClose()
                             tip: (Settings.closeToTray && App.trayAvailable) ? qsTr("Скрыть в трей") : qsTr("Выход")
                             anchors.verticalCenter: parent.verticalCenter }
            }
        }

        // ---------- кнопки окна (карточка): закрепить, полоска, главное окно, закрыть ----------
        Row {
            id: topBtns
            visible: !mini.compact
            property bool hovered: b1.hovered || b2.hovered || b3.hovered || b4.hovered
            anchors { right: parent.right; rightMargin: 6; top: parent.top; topMargin: 6 }
            spacing: 0
            opacity: frame.hot ? 1 : 0.55
            Behavior on opacity { NumberAnimation { duration: 120 } }
            IconButton {
                id: b1
                icon: Mini.onTop ? "pinFill" : "pin"; iconSize: 13
                tip: Mini.onTop ? qsTr("Не держать поверх других окон") : qsTr("Поверх других окон")
                onClicked: Mini.setOnTop(!Mini.onTop)
            }
            IconButton {
                id: b2
                icon: "chevronUp"; iconSize: 13
                tip: qsTr("Свернуть в полоску")
                onClicked: Mini.setCompact(true)
            }
            IconButton {
                id: b3
                icon: "maximize"; iconSize: 13
                tip: qsTr("Открыть главное окно (двойной клик)")
                onClicked: Mini.close()
            }
            IconButton {
                id: b4
                icon: "close"; iconSize: 13
                tip: (Settings.closeToTray && App.trayAvailable) ? qsTr("Скрыть в трей (музыка продолжит играть)") : qsTr("Выход")
                onClicked: Mini.requestClose()
            }
        }

        // тонкая полоса прогресса трека снизу
        Rectangle {
            visible: Player.canSeek
            anchors { left: parent.left; right: parent.right; bottom: parent.bottom; leftMargin: frame.radius; rightMargin: frame.radius }
            height: 2
            color: Theme.track
            Rectangle {
                height: parent.height
                width: Player.duration > 0 ? parent.width * Math.min(1, Player.position / Player.duration) : 0
                color: Theme.text2
            }
        }
    }

    Timer { id: volTip; interval: 1200 }
}
