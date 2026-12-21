import QtQuick
import QtQuick.Layouts

// Строка настроек: заголовок + пояснение слева, элемент управления справа
Rectangle {
    id: root
    property string title: ""
    property string hint: ""
    default property alias control: holder.data
    implicitHeight: Math.max(58, col.implicitHeight + 22)
    radius: 10
    color: Theme.card
    RowLayout {
        anchors.fill: parent
        anchors.leftMargin: 16
        anchors.rightMargin: 16
        spacing: 16
        Column {
            id: col
            Layout.fillWidth: true
            spacing: 3
            Text { width: parent.width; text: root.title; color: Theme.text; font.pixelSize: 14; wrapMode: Text.WordWrap }
            Text {
                width: parent.width
                visible: root.hint !== ""
                text: root.hint
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
        }
        Item {
            id: holder
            Layout.preferredWidth: childrenRect.width
            Layout.preferredHeight: childrenRect.height
        }
    }
}
