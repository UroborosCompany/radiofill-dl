import QtQuick
import QtQuick.Controls

// Точная громкость: колесо ±1 %, Shift ±5 %, Ctrl ±0,5 %; клик по числу — ввод точного значения
Row {
    id: root
    spacing: 6
    property real sliderWidth: 140
    readonly property real vol: Player.volume
    readonly property real maxVol: Player.maxVolume
    readonly property bool muted: Player.muted
    property real _acc: 0

    function fmt(v) {
        var r = Math.round(v * 10) / 10
        return (r % 1 === 0 ? r.toFixed(0) : r.toFixed(1).replace(".", ",")) + " %"
    }
    function stepFor(mods) {
        if (mods & Qt.ShiftModifier) return 5
        if (mods & Qt.ControlModifier) return 0.5
        return 1
    }
    function handleWheel(w) {
        var d = w.angleDelta.y !== 0 ? w.angleDelta.y : w.angleDelta.x
        if (w.inverted) d = -d
        _acc += d
        var steps = _acc > 0 ? Math.floor(_acc / 120) : Math.ceil(_acc / 120)
        if (steps === 0 && Math.abs(d) >= 120) steps = d > 0 ? 1 : -1
        if (steps !== 0) {
            _acc -= steps * 120
            Player.stepVolume(steps * stepFor(w.modifiers))
            tipTimer.restart()
        }
        w.accepted = true
    }

    IconButton {
        id: muteBtn
        anchors.verticalCenter: parent.verticalCenter
        icon: (root.muted || root.vol <= 0) ? "vol0" : root.vol < 50 ? "vol1" : "vol2"
        tip: root.muted ? qsTr("Включить звук (M)") : qsTr("Без звука (M)")
        onClicked: Player.toggleMute()
        onWheel: (w) => root.handleWheel(w)
    }

    Item {
        id: slider
        width: root.sliderWidth
        height: 24
        anchors.verticalCenter: parent.verticalCenter
        activeFocusOnTab: true
        readonly property real frac: root.maxVol > 0 ? Math.min(1, root.vol / root.maxVol) : 0
        readonly property bool hot: area.containsMouse || area.pressed || tipTimer.running || activeFocus

        Rectangle {
            id: track
            anchors.verticalCenter: parent.verticalCenter
            width: parent.width
            height: slider.hot ? 6 : 4
            radius: height / 2
            color: Theme.track
            Behavior on height { NumberAnimation { duration: 120 } }
            Rectangle {
                height: parent.height
                radius: parent.radius
                width: Math.max(height, parent.width * slider.frac)
                visible: slider.frac > 0
                opacity: root.muted ? 0.35 : 1
                gradient: Gradient {
                    orientation: Gradient.Horizontal
                    GradientStop { position: 0; color: Theme.fill1 }
                    GradientStop { position: 1; color: Theme.fill2 }
                }
            }
            // отметка 100 %, когда разрешено усиление до 150 %
            Rectangle {
                visible: root.maxVol > 100
                width: 2; height: parent.height + 4
                anchors.verticalCenter: parent.verticalCenter
                x: parent.width * 100 / root.maxVol - 1
                color: Theme.text2
                opacity: 0.6
            }
        }
        Rectangle {
            id: knob
            width: 12; height: 12; radius: 6
            color: Theme.fill2
            anchors.verticalCenter: parent.verticalCenter
            x: slider.width * slider.frac - width / 2
            opacity: slider.hot ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 120 } }
        }
        Rectangle {
            id: tip
            visible: slider.hot && (area.pressed || tipTimer.running || area.containsMouse)
            color: Theme.popup
            border.color: Theme.line
            radius: 6
            width: tipText.implicitWidth + 16
            height: tipText.implicitHeight + 6
            x: Math.max(-20, Math.min(slider.width - width + 20, knob.x + knob.width / 2 - width / 2))
            y: -height - 6
            Text {
                id: tipText
                anchors.centerIn: parent
                text: area.containsMouse && !area.pressed && !tipTimer.running
                      ? root.fmt(area.hoverValue) : root.fmt(root.vol)
                color: Theme.text
                font.pixelSize: 12
            }
        }
        MouseArea {
            id: area
            anchors.fill: parent
            anchors.topMargin: -4
            anchors.bottomMargin: -4
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            property real hoverValue: Math.round(Math.max(0, Math.min(1, mouseX / slider.width)) * root.maxVol)
            function apply(mx) {
                Player.setVolume(Math.round(Math.max(0, Math.min(1, mx / slider.width)) * root.maxVol))
            }
            onPressed: (m) => { slider.forceActiveFocus(); apply(m.x) }
            onPositionChanged: (m) => { if (pressed) apply(m.x) }
            onWheel: (w) => root.handleWheel(w)
        }
        Keys.onPressed: (e) => {
            var s = root.stepFor(e.modifiers)
            if (e.key === Qt.Key_Up || e.key === Qt.Key_Right) { Player.stepVolume(s); tipTimer.restart(); e.accepted = true }
            else if (e.key === Qt.Key_Down || e.key === Qt.Key_Left) { Player.stepVolume(-s); tipTimer.restart(); e.accepted = true }
            else if (e.key === Qt.Key_Home) { Player.setVolume(0); e.accepted = true }
            else if (e.key === Qt.Key_End) { Player.setVolume(root.maxVol); e.accepted = true }
        }
        Timer { id: tipTimer; interval: 900 }
    }

    // процент; клик — поле точного ввода
    Item {
        width: 52
        height: 28
        anchors.verticalCenter: parent.verticalCenter
        Text {
            id: pct
            visible: !edit.visible
            anchors.fill: parent
            horizontalAlignment: Text.AlignRight
            verticalAlignment: Text.AlignVCenter
            text: root.muted ? "—" : root.fmt(root.vol)
            color: pctArea.containsMouse ? Theme.text : Theme.text
            opacity: pctArea.containsMouse ? 1 : 0.9
            font.pixelSize: 13
            font.underline: pctArea.containsMouse
            font.features: { "tnum": 1 }
            MouseArea {
                id: pctArea
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.IBeamCursor
                onClicked: {
                    edit.text = String(Math.round(root.vol * 10) / 10).replace(".", ",")
                    edit.visible = true
                    edit.forceActiveFocus()
                    edit.selectAll()
                }
                onWheel: (w) => root.handleWheel(w)
            }
            AppToolTip { visible: pctArea.containsMouse; delay: 700
                         text: qsTr("Нажмите, чтобы ввести точное значение.\nКолесо: ±1 %, Shift: ±5 %, Ctrl: ±0,5 %") }
        }
        TextField {
            id: edit
            visible: false
            anchors.fill: parent
            leftPadding: 4; rightPadding: 4; topPadding: 0; bottomPadding: 0
            horizontalAlignment: Text.AlignRight
            color: Theme.text
            font.pixelSize: 13
            selectByMouse: true
            validator: RegularExpressionValidator { regularExpression: /^\d{0,3}([.,]\d?)?$/ }
            background: Rectangle { radius: 6; color: Theme.input; border.color: Theme.text2 }
            function commit() {
                var v = parseFloat(text.replace(",", "."))
                if (!isNaN(v)) Player.setVolume(Math.max(0, Math.min(root.maxVol, v)))
                visible = false
            }
            onAccepted: commit()
            Keys.onEscapePressed: visible = false
            onActiveFocusChanged: if (!activeFocus && visible) commit()
        }
    }
}
