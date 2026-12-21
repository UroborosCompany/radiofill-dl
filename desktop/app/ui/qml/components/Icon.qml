import QtQuick
import QtQuick.Window

// Векторная иконка из app/ui/icons.py, перекрашенная в нужный цвет
Image {
    id: root
    property string name: ""
    property color color: Theme.text
    property real size: 18
    width: size
    height: size
    fillMode: Image.PreserveAspectFit
    smooth: true
    mipmap: true
    readonly property int px: Math.ceil(size * Math.max(1, Screen.devicePixelRatio))
    sourceSize: Qt.size(px, px)
    source: name ? "image://icon/" + name + "/" + String(color).substring(1) : ""
}
