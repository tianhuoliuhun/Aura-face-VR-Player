import QtQuick
import QtQuick.Controls

Slider {
    id: control
    readonly property color accent: "#5CE1E6"
    implicitHeight: 20
    hoverEnabled: true
    focusPolicy: Qt.NoFocus

    background: Rectangle {
        x: control.leftPadding
        y: control.topPadding + control.availableHeight / 2 - height / 2
        width: control.availableWidth
        height: control.hovered ? 5 : 4
        radius: height / 2
        color: Qt.rgba(1, 1, 1, 0.16)
        Behavior on height { NumberAnimation { duration: 100 } }

        Rectangle {
            width: control.visualPosition * parent.width
            height: parent.height
            radius: parent.radius
            color: control.accent
        }
    }

    handle: Rectangle {
        x: control.leftPadding + control.visualPosition * (control.availableWidth - width)
        y: control.topPadding + control.availableHeight / 2 - height / 2
        width: control.hovered || control.pressed ? 14 : 11
        height: width
        radius: width / 2
        color: control.pressed ? "#FFFFFF" : control.accent
        border.width: 2
        border.color: Qt.rgba(0.05, 0.08, 0.12, 0.9)
        Behavior on width { NumberAnimation { duration: 100 } }
    }
}
