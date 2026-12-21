import QtQuick
import QtQuick.Controls

// Выпадающий список: options = [{value, label, section?}]. Разделы показываются подзаголовками.
Item {
    id: root
    property var options: []
    property string value: ""
    property string placeholder: qsTr("Не выбрано")
    property string prefix: ""            // «Пресет: »
    property string suffix: ""            // напр. « •» — изменён
    property real popupWidth: Math.max(width, 260)
    property real maxPopupHeight: 380
    property bool openUp: false
    property bool compact: false
    readonly property string valueLabel: {
        for (var i = 0; i < options.length; i++) if (options[i].value === value) return options[i].label
        return placeholder
    }
    signal picked(string value)
    signal aboutToOpen()

    implicitWidth: Math.min(280, btnRow.implicitWidth + 30)
    implicitHeight: compact ? 30 : 34

    Rectangle {
        anchors.fill: parent
        radius: 8
        color: area.containsMouse || popup.visible ? Theme.cardHover : Theme.card
        border.color: popup.visible ? Theme.text2 : Theme.line
        Row {
            id: btnRow
            anchors { left: parent.left; leftMargin: 12; right: parent.right; rightMargin: 10; verticalCenter: parent.verticalCenter }
            spacing: 6
            Text {
                width: parent.width - chev.width - parent.spacing
                anchors.verticalCenter: parent.verticalCenter
                text: root.prefix + root.valueLabel + root.suffix
                color: Theme.text
                font.pixelSize: 13
                elide: Text.ElideRight
            }
            Icon {
                id: chev
                anchors.verticalCenter: parent.verticalCenter
                name: "chevronDown"
                size: 14
                color: Theme.text2
            }
        }
        MouseArea {
            id: area
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: {
                if (popup.visible) { popup.close(); return }
                root.aboutToOpen()
                popup.open()
            }
        }
    }

    Popup {
        id: popup
        width: root.popupWidth
        height: Math.min(root.maxPopupHeight, list.contentHeight + 12)
        x: root.width - width > 0 ? 0 : root.width - width
        y: root.openUp ? -height - 6 : root.height + 6
        padding: 6
        focus: true
        closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutsideParent
        background: Rectangle { color: Theme.popup; radius: 10; border.color: Theme.line }
        contentItem: ListView {
            id: list
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar {}
            model: root.options
            section.property: "section"
            section.criteria: ViewSection.FullString
            section.delegate: Text {
                required property string section
                width: list.width
                visible: section !== ""
                height: section !== "" ? 26 : 0
                leftPadding: 10
                verticalAlignment: Text.AlignBottom
                bottomPadding: 4
                text: section.toUpperCase()
                color: Theme.text2
                font.pixelSize: 10
                font.weight: Font.Bold
                font.letterSpacing: 0.8
            }
            delegate: Rectangle {
                required property var modelData
                width: list.width
                height: 32
                radius: 6
                color: itemArea.containsMouse ? Theme.hl : "transparent"
                Icon {
                    id: tick
                    x: 8
                    anchors.verticalCenter: parent.verticalCenter
                    name: "check"
                    size: 14
                    color: Theme.text
                    visible: modelData.value === root.value
                }
                Text {
                    anchors { left: parent.left; leftMargin: 30; right: parent.right; rightMargin: 10; verticalCenter: parent.verticalCenter }
                    text: modelData.label
                    color: Theme.text
                    font.pixelSize: 13
                    font.weight: modelData.value === root.value ? Font.DemiBold : Font.Normal
                    elide: Text.ElideRight
                }
                MouseArea {
                    id: itemArea
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: {
                        var v = modelData.value
                        popup.close()
                        Qt.callLater(function () { root.picked(v) })
                    }
                }
            }
        }
    }
}
