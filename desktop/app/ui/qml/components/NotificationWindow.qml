import QtQuick
import QtQuick.Window

// Уведомление в углу экрана (этап 6). Таких окон три (слоты); что и где показывать, решает Notify (Python).
// Не забирает фокус, держится поверх окон. Мышь над карточкой — не исчезает; щелчок — открыть программу;
// колесо — громкость, как в мини-плеере.
Window {
    id: win
    property int slot: 0
    objectName: "notifyWindow" + slot
    transientParent: null
    title: qsTr("RadioFill DL — уведомление")
    flags: Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint | Qt.WindowDoesNotAcceptFocus
    color: "transparent"
    width: Notify.windowWidth
    height: Notify.windowHeight
    visible: false

    readonly property var d: Notify.slots[slot] || ({})
    readonly property bool has: d.id !== undefined
    property int shownId: 0
    property int shownStamp: 0
    property bool closing: false
    readonly property bool hot: area.containsMouse || closeBtn.hovered || act1.hovered || act2.hovered
    readonly property bool starred: { Heard.rev; return d.kind === "radio" && !!d.title && Heard.isStarred(d.artist || "", d.title || "") }
    property real _acc: 0

    Component.onCompleted: Notify.registerWindow(win)
    onDChanged: sync()

    function sync() {
        var dd = Notify.slots[slot] || ({})       // свежие данные (привязки has/d могут ещё не обновиться)
        if (dd.id === undefined) {
            if (!closing) { life.stop(); win.visible = false; shownId = 0 }
            return
        }
        if (dd.id !== shownId) {                   // новое уведомление в этом слоте
            outAnim.stop(); moveAnim.stop()
            closing = false
            shownId = dd.id
            shownStamp = dd.stamp
            win.x = dd.x; win.y = dd.y
            card.opacity = 0
            card.slide = slideFrom()
            card.scale = 1
            win.visible = true
            inAnim.restart()
            restartLife()
            return
        }
        if (dd.x !== win.x) win.x = dd.x
        if (dd.y !== win.y && moveAnim.to !== dd.y || dd.y !== win.y && !moveAnim.running) {   // стопка сдвинулась
            moveAnim.to = dd.y
            moveAnim.restart()
        }
        if (dd.stamp !== shownStamp) {             // то же место, новое содержимое (сменилась песня)
            shownStamp = dd.stamp
            if (closing) { outAnim.stop(); closing = false; card.opacity = 1; card.slide = 0 }
            pulse.restart()
            restartLife()
        }
    }
    function slideFrom() { return (Settings.notifyCorner || "br").slice(-1) === "l" ? -28 : 28 }
    function restartLife() {
        life.stop()
        card.progress = 1
        life.duration = Math.max(2, Settings.notifyDuration || 6) * 1000
        life.start()
        if (hot) life.pause()
    }
    function dismiss() {
        if (closing || !shownId) return
        closing = true
        life.stop()
        outAnim.restart()
    }
    function wheel(w) {
        var dd = w.angleDelta.y !== 0 ? w.angleDelta.y : w.angleDelta.x
        if (w.inverted) dd = -dd
        _acc += dd
        var steps = _acc > 0 ? Math.floor(_acc / 120) : Math.ceil(_acc / 120)
        if (steps === 0 && Math.abs(dd) >= 120) steps = dd > 0 ? 1 : -1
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
    onHotChanged: if (life.running || life.paused) { if (hot) life.pause(); else life.resume() }

    NumberAnimation { id: life; target: card; property: "progress"; from: 1; to: 0; onFinished: if (!win.closing && card.progress <= 0) win.dismiss() }
    ParallelAnimation {
        id: inAnim
        NumberAnimation { target: card; property: "opacity"; to: 1; duration: 200; easing.type: Easing.OutCubic }
        NumberAnimation { target: card; property: "slide"; to: 0; duration: 260; easing.type: Easing.OutCubic }
    }
    SequentialAnimation {
        id: outAnim
        ParallelAnimation {
            NumberAnimation { target: card; property: "opacity"; to: 0; duration: 180; easing.type: Easing.InCubic }
            NumberAnimation { target: card; property: "slide"; to: win.slideFrom(); duration: 200; easing.type: Easing.InCubic }
        }
        ScriptAction {
            script: {
                var id = win.shownId
                win.visible = false
                win.closing = false
                win.shownId = 0
                Notify.dismiss(id)
            }
        }
    }
    NumberAnimation { id: moveAnim; target: win; property: "y"; duration: 180; easing.type: Easing.OutCubic }
    SequentialAnimation {
        id: pulse
        NumberAnimation { target: card; property: "scale"; to: 1.025; duration: 90 }
        NumberAnimation { target: card; property: "scale"; to: 1; duration: 140 }
    }
    Timer { id: volTip; interval: 1200 }

    Item {
        id: card
        property real slide: 0
        property real progress: 1
        x: Notify.pad + slide
        y: Notify.pad
        width: Notify.cardWidth
        height: Notify.cardHeight
        opacity: 0

        // мягкая тень
        Repeater {
            model: 4
            Rectangle {
                anchors.fill: parent
                anchors.margins: -(index + 1) * 2.5
                anchors.topMargin: -(index + 1) * 1.5
                anchors.bottomMargin: -(index + 1) * 3.5
                radius: 14 + (index + 1) * 2.5
                color: "transparent"
                border.width: 2.5
                border.color: Qt.rgba(0, 0, 0, Theme.isDark ? 0.16 - index * 0.035 : 0.09 - index * 0.02)
            }
        }
        Rectangle {
            id: bg
            anchors.fill: parent
            radius: 14
            border.color: Theme.line
            clip: true
            gradient: Gradient {
                GradientStop { position: 0; color: Theme.bg1 }
                GradientStop { position: 1; color: Theme.bar }
            }
            // оставшееся время — тонкая полоска снизу
            Rectangle {
                anchors { left: parent.left; bottom: parent.bottom; leftMargin: 14; bottomMargin: 1 }
                width: (parent.width - 28) * card.progress
                height: 2
                radius: 1
                color: Theme.text2
                opacity: win.hot ? 0 : 0.35
                Behavior on opacity { NumberAnimation { duration: 150 } }
            }
        }

        MouseArea {
            id: area
            anchors.fill: parent
            hoverEnabled: true
            acceptedButtons: Qt.LeftButton | Qt.RightButton
            cursorShape: Qt.PointingHandCursor
            onClicked: (m) => {
                if (m.button === Qt.LeftButton) Notify.activate(win.shownId)
                win.dismiss()           // правый щелчок — просто убрать
            }
            onWheel: (w) => win.wheel(w)
        }

        // ---------- картинка ----------
        Item {
            id: art
            x: 14
            anchors.verticalCenter: parent.verticalCenter
            width: 64; height: 64
            Cover {
                anchors.fill: parent
                visible: win.d.artKind === "cover"
                radius: 8
                source: win.d.art || ""
                fallbackIcon: "note"
            }
            StationArt {
                anchors.fill: parent
                visible: win.d.artKind === "station"
                radius: 8
                name: win.d.artName || ""
                favicon: win.d.art || ""
            }
            Rectangle {
                anchors.fill: parent
                visible: win.d.artKind === "icon"
                radius: 8
                color: Theme.hl
                Icon { anchors.centerIn: parent; name: win.d.icon || "logo"; size: 34; color: Theme.text }
            }
            // значок вида: запись — красная точка, YouTube / радио — ничего лишнего
            Rectangle {
                visible: win.d.kind === "record"
                anchors { right: parent.right; bottom: parent.bottom; margins: -3 }
                width: 18; height: 18; radius: 9
                color: Theme.bg1
                Rectangle { anchors.centerIn: parent; width: 10; height: 10; radius: 5; color: Theme.red }
            }
        }

        // ---------- текст ----------
        Column {
            anchors { left: art.right; leftMargin: 12; right: acts.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
            spacing: 2
            Text {
                width: parent.width
                text: volTip.running ? qsTr("Громкость ") + win.fmtVol(Player.volume) : (win.d.header || "")
                color: volTip.running ? Theme.text : Theme.dim
                font.pixelSize: 11
                font.weight: volTip.running ? Font.DemiBold : Font.Normal
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                text: win.d.title || ""
                color: Theme.text
                font.pixelSize: 15
                font.weight: Font.DemiBold
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                visible: text !== ""
                text: win.d.subtitle || ""
                color: Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }
        }

        // ---------- кнопки ----------
        IconButton {
            id: closeBtn
            anchors { right: parent.right; top: parent.top; rightMargin: 4; topMargin: 4 }
            icon: "close"; iconSize: 12
            opacity: win.hot ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 120 } }
            tip: qsTr("Закрыть")
            onClicked: win.dismiss()
        }
        Row {
            id: acts
            anchors { right: parent.right; rightMargin: 8; bottom: parent.bottom; bottomMargin: 10 }
            spacing: 0
            width: act1.visible || act2.visible ? implicitWidth : 0
            IconButton {
                id: act1
                visible: win.d.kind === "radio" && !win.d.sample || win.d.kind === "track" && !win.d.local
                         || win.d.kind === "record"
                icon: win.d.kind === "radio" ? (win.starred ? "starFill" : "star")
                    : win.d.kind === "track" ? (Player.isLiked ? "heartFill" : "heart")
                    : "folder"
                iconSize: 17
                iconColor: win.d.kind === "track" && Player.isLiked ? Theme.fill2
                         : (win.starred || hovered) ? Theme.text : Theme.text2
                tip: win.d.kind === "radio" ? (win.starred ? qsTr("Убрать из «Услышано на радио»") : qsTr("Отметить песню (Услышано на радио)"))
                   : win.d.kind === "track" ? (Player.isLiked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»"))
                   : qsTr("Показать файл в папке")
                onClicked: {
                    if (win.d.kind === "radio") Heard.toggle(win.d.artist || "", win.d.title || "", win.d.station || "", win.d.stationUuid || "")
                    else if (win.d.kind === "track") Player.toggleLike()
                    else Rec.openFolder(win.d.recId || 0)
                    win.restartLife()
                }
                onWheel: (w) => win.wheel(w)
            }
            IconButton {
                id: act2
                visible: win.d.kind === "radio" || win.d.kind === "track"
                icon: win.d.kind === "track" ? "next" : (Player.isPlaying ? "pause" : "play")
                iconSize: 17
                enabled: win.d.kind === "track" ? Player.hasNext : Player.hasMedia
                tip: win.d.kind === "track" ? qsTr("Следующий трек") : (Player.isPlaying ? qsTr("Пауза") : qsTr("Слушать"))
                onClicked: {
                    if (win.d.kind === "track") Player.next()
                    else if (Player.isPlaying || Player.state === "paused") Player.toggle()
                    else Player.playLast()
                    win.restartLife()
                }
                onWheel: (w) => win.wheel(w)
            }
        }
    }
}
