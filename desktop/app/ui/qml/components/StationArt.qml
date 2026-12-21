import QtQuick

// Обложка станции: логотип (favicon) или градиент с первой буквой названия
Rectangle {
    id: root
    property string name: ""
    property string favicon: ""
    property real iconScale: 0.36
    radius: 8
    clip: true

    function hue(s) {
        var h = 0
        for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360
        return h / 360
    }
    readonly property real h: hue(name || "?")
    gradient: Gradient {
        orientation: Gradient.Vertical
        GradientStop { position: 0; color: Qt.hsla(root.h, 0.16, Theme.isDark ? 0.42 : 0.62, 1) }
        GradientStop { position: 1; color: Qt.hsla(root.h, 0.12, Theme.isDark ? 0.20 : 0.42, 1) }
    }

    Text {
        anchors.centerIn: parent
        visible: logo.status !== Image.Ready
        text: (root.name || "?").replace(/^[^\p{L}\p{N}]+/u, "").charAt(0).toUpperCase() || "♪"
        color: "#E6FFFFFF"
        font.pixelSize: Math.max(12, root.height * 0.42)
        font.weight: Font.DemiBold
    }
    Rectangle {
        // светлая подложка под логотип, чтобы прозрачные PNG читались
        anchors.fill: parent
        visible: logo.status === Image.Ready
        color: Theme.isDark ? "#2E3034" : "#FFFFFF"
    }
    Image {
        id: logo
        anchors.fill: parent
        anchors.margins: root.width > 80 ? root.width * 0.1 : 3
        source: root.favicon && /^https?:/.test(root.favicon) ? root.favicon : ""
        fillMode: Image.PreserveAspectFit
        asynchronous: true
        cache: true
        smooth: true
        mipmap: true
        sourceSize: Qt.size(256, 256)
        opacity: status === Image.Ready ? 1 : 0
        Behavior on opacity { NumberAnimation { duration: 180 } }
    }
}
