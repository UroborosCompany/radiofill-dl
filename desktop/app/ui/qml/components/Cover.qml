import QtQuick
import QtQuick.Window

// Обложка трека / альбома / плейлиста; round — круглая (исполнитель)
Rectangle {
    id: root
    property string source: ""
    property bool round: false
    property string fallbackIcon: "note"
    radius: round ? width / 2 : 4
    color: Theme.isDark ? "#2C2E32" : "#D9DBDF"
    clip: true

    readonly property int px: Math.ceil(Math.max(width, height) * Math.max(1, Screen.devicePixelRatio))
    // картинки Google умеют отдавать круглую обрезку с прозрачным фоном (=sN-cc-rp)
    function sized(u) {
        if (!u) return ""
        if (/(googleusercontent|ggpht)\.com/.test(u)) {
            var base = u.replace(/=[^=\/]*$/, "")
            var s = Math.max(60, Math.min(1200, px))
            return base + (root.round ? "=s" + s + "-cc-rp" : "=w" + s + "-h" + s + "-l90-rj")
        }
        return u
    }

    Icon {
        anchors.centerIn: parent
        visible: img.status !== Image.Ready
        name: root.fallbackIcon
        size: Math.max(14, root.width * 0.34)
        color: Theme.dim
    }
    // превью видео hqdefault/sddefault (4:3) содержат чёрные полосы сверху и снизу — увеличиваем, чтобы их обрезать
    readonly property bool letterbox: /i\.ytimg\.com\/vi\/[^\/]+\/(hq|sd)default/.test(source)
    Image {
        id: img
        anchors.centerIn: parent
        width: parent.width
        height: root.letterbox ? parent.height / 0.75 : parent.height
        source: root.sized(root.source)
        fillMode: Image.PreserveAspectCrop
        asynchronous: true
        cache: true
        smooth: true
        mipmap: true
        sourceSize: Qt.size(root.px, root.px)
        opacity: status === Image.Ready ? 1 : 0
        Behavior on opacity { NumberAnimation { duration: 160 } }
    }
}
