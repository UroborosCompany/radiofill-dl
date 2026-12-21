import QtQuick

Column {
    id: root
    property string icon: "radio"
    property string title: ""
    property string text: ""
    spacing: 10
    // Сколько места доступно. По умолчанию — ширина родителя, но если родитель сам подстраивается
    // под содержимое (Column), задайте availableWidth явно — иначе ширина «схлопывается».
    property real availableWidth: parent ? parent.width - 40 : 360
    property real maxWidth: 440
    width: Math.max(240, Math.min(availableWidth, maxWidth))
    Icon { anchors.horizontalCenter: parent.horizontalCenter; name: root.icon; size: 44; color: Theme.dim }
    Text {
        width: parent.width
        horizontalAlignment: Text.AlignHCenter
        text: root.title
        color: Theme.text
        font.pixelSize: 18
        font.weight: Font.DemiBold
        wrapMode: Text.WordWrap
    }
    Text {
        width: parent.width
        horizontalAlignment: Text.AlignHCenter
        visible: text !== ""
        text: root.text
        color: Theme.text2
        font.pixelSize: 13
        wrapMode: Text.WordWrap
        lineHeight: 1.2
    }
}
