import QtQuick
import QtQuick.Controls

// Выпадающий фильтр с поиском по списку (страны, жанры, языки…)
Item {
    id: root
    property string label: ""            // «Страна»
    property string allText: qsTr("Все")
    property var options: []             // [{value, label, count}]
    property string value: ""
    property string valueLabel: {
        if (!value) return allText
        for (var i = 0; i < options.length; i++) if (options[i].value === value) return options[i].label
        return value
    }
    property bool searchable: options.length > 12
    signal picked(string value)

    implicitWidth: btn.implicitWidth
    implicitHeight: 34

    PillButton {
        id: btn
        anchors.fill: parent
        text: root.label + ": " + root.valueLabel
        checked: root.value !== ""
        icon: "chevronDown"
        onClicked: { popup.open(); filter.text = ""; if (root.searchable) filter.forceActiveFocus() }
    }

    Popup {
        id: popup
        y: root.height + 6
        width: 280
        height: Math.min(420, content.implicitHeight + 16)
        padding: 8
        modal: false
        focus: true
        closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
        background: Rectangle {
            color: Theme.popup
            radius: 10
            border.color: Theme.line
        }
        contentItem: Column {
            id: content
            spacing: 6
            TextField {
                id: filter
                visible: root.searchable
                width: parent.width
                placeholderText: qsTr("Найти…")
                color: Theme.text
                placeholderTextColor: Theme.text2
                font.pixelSize: 13
                background: Rectangle { radius: 8; color: Theme.input; border.color: Theme.line }
                Keys.onReturnPressed: if (list.count > 0) { root.picked(list.model[0].value); popup.close() }
            }
            ListView {
                id: list
                width: parent.width
                height: Math.min(contentHeight, 420 - 16 - (filter.visible ? filter.height + 6 : 0))
                clip: true
                boundsBehavior: Flickable.StopAtBounds
                ScrollBar.vertical: ScrollBar {}
                model: {
                    var q = filter.text.trim().toLowerCase()
                    var out = [{ value: "", label: root.allText, count: 0 }]
                    for (var i = 0; i < root.options.length; i++) {
                        var o = root.options[i]
                        if (!q || o.label.toLowerCase().indexOf(q) >= 0) out.push(o)
                    }
                    return q ? out.slice(1) : out
                }
                delegate: Rectangle {
                    required property var modelData
                    width: list.width
                    height: 32
                    radius: 6
                    color: itemArea.containsMouse ? Theme.hl : "transparent"
                    Text {
                        anchors { left: parent.left; leftMargin: 10; right: cnt.left; rightMargin: 8; verticalCenter: parent.verticalCenter }
                        text: modelData.label
                        color: Theme.text
                        font.pixelSize: 13
                        font.weight: modelData.value === root.value ? Font.Bold : Font.Normal
                        elide: Text.ElideRight
                    }
                    Text {
                        id: cnt
                        anchors { right: parent.right; rightMargin: 10; verticalCenter: parent.verticalCenter }
                        text: modelData.count ? modelData.count : ""
                        color: Theme.text2
                        font.pixelSize: 11
                    }
                    MouseArea {
                        id: itemArea
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: { root.picked(modelData.value); popup.close() }
                    }
                }
            }
        }
    }
}
