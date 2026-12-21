import QtQuick
import QtQuick.Controls

// Карточка станции в сетке (как .card в макете)
Item {
    id: root
    property var station: ({})
    property string uuid: station.uuid || ""
    // текущая — только если сейчас играет радио (не трек YouTube и не запись с диска)
    readonly property bool isCurrent: uuid !== "" && !Player.isTrack && Player.station.uuid === uuid
    readonly property bool isActive: isCurrent && Player.isPlaying
    signal play()
    signal menu(real x, real y)
    readonly property bool hovered: hov.hovered
    HoverHandler { id: hov }

    Rectangle {
        id: bg
        anchors.fill: parent
        radius: 10
        color: root.hovered ? Theme.cardHover : Theme.card
        border.color: root.isCurrent ? Theme.line : "transparent"
        Behavior on color { ColorAnimation { duration: 150 } }

        StationArt {
            id: art
            x: 12; y: 12
            width: parent.width - 24
            height: width
            name: root.station.name || ""
            favicon: root.station.favicon || ""
        }
        Text {
            id: title
            anchors { left: parent.left; right: parent.right; top: art.bottom; margins: 12; topMargin: 10 }
            text: root.station.name || ""
            color: Theme.text
            font.pixelSize: 14
            font.weight: Font.DemiBold
            elide: Text.ElideRight
        }
        Text {
            anchors { left: parent.left; right: parent.right; top: title.bottom; leftMargin: 12; rightMargin: 12; topMargin: 2 }
            text: root.station.subtitle || root.station.metaText || ""
            color: Theme.text2
            font.pixelSize: 12
            elide: Text.ElideRight
        }
        // кнопка Play, появляется при наведении
        Rectangle {
            id: playBtn
            width: 42; height: 42; radius: 21
            color: Theme.btn
            // Позиция привязана к обложке без анимации (иначе при запуске, пока карточки получают
            // размер, кнопка «съезжала» сверху вниз). Анимируется только лёгкий подъём при наведении.
            x: art.x + art.width - width - 8
            y: art.y + art.height - height - 8
            property real lift: (root.hovered || root.isCurrent) ? 0 : 6
            Behavior on lift { NumberAnimation { duration: 160 } }
            transform: Translate { y: playBtn.lift }
            opacity: (root.hovered || root.isCurrent) ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 160 } }
            Icon {
                anchors.centerIn: parent
                anchors.horizontalCenterOffset: root.isActive ? 0 : 1
                visible: !(root.isActive && !playArea.containsMouse)
                name: root.isActive ? "pause" : "play"
                size: 16
                color: Theme.btnIcon
            }
            EqBars {
                anchors.centerIn: parent
                visible: root.isActive && !playArea.containsMouse
                running: visible && Player.state === "playing"
                color: Theme.btnIcon
            }
            MouseArea {
                id: playArea
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.PointingHandCursor
                onClicked: root.isCurrent ? Player.toggle() : root.play()
            }
        }
        // отметка «в Моих станциях»
        Icon {
            visible: !!root.station.isFav
            name: "heartFill"
            size: 14
            color: "#E6FFFFFF"
            x: art.x + 8; y: art.y + 8
        }
    }
    MouseArea {
        id: area
        anchors.fill: parent
        z: -1
        hoverEnabled: true
        acceptedButtons: Qt.LeftButton | Qt.RightButton
        cursorShape: Qt.PointingHandCursor
        onClicked: (m) => {
            if (m.button === Qt.RightButton) root.menu(m.x, m.y)
            else if (root.isCurrent) Player.toggle()
            else root.play()
        }
        onDoubleClicked: (m) => { if (m.button === Qt.LeftButton && !root.isCurrent) root.play() }
    }
    AppToolTip { visible: root.hovered && title.truncated; text: root.station.name || ""; delay: 800 }
}
