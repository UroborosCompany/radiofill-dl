import QtQuick
import QtQuick.Controls

// Подсказка в стиле программы (тёмная/светлая по теме). below — показывать под элементом
// (для кнопок у верхнего края всплывающих окон: эквалайзер и т. п., чтобы не налезать на рамку окна)
ToolTip {
    id: tt
    property bool below: false
    delay: 600
    y: below ? parent.height + 6 : -implicitHeight - 6
    margins: 8
    topPadding: 6; bottomPadding: 6; leftPadding: 10; rightPadding: 10
    font.pixelSize: 12
    contentItem: Text {
        text: tt.text
        font: tt.font
        color: Theme.text
        wrapMode: Text.Wrap
        width: Math.min(implicitWidth, 380)
    }
    background: Rectangle {
        color: Theme.popup
        radius: 7
        border.color: Theme.isDark ? "#26FFFFFF" : "#1F000000"
    }
    enter: Transition { NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 90 } }
    exit: Transition { NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 70 } }
}
