import QtQuick
import QtQuick.Controls

Button {
    id: btn
    property bool primary: false
    property bool danger: false
    property bool compact: false
    readonly property color accent: "#5CE1E6"

    implicitHeight: compact ? 28 : 34
    implicitWidth: Math.max(compact ? 30 : 54, label.implicitWidth + (compact ? 18 : 26))
    hoverEnabled: true
    focusPolicy: Qt.NoFocus

    background: Rectangle {
        radius: compact ? 8 : 10
        color: {
            if (!btn.enabled) return Qt.rgba(1, 1, 1, 0.03)
            if (btn.danger && btn.hovered) return Qt.rgba(0.94, 0.33, 0.31, 0.85)
            if (btn.primary) return btn.down ? Qt.rgba(0.30, 0.78, 0.82, 1.0)
                                 : btn.hovered ? Qt.rgba(0.42, 0.92, 0.94, 1.0)
                                 : Qt.rgba(0.36, 0.88, 0.90, 0.92)
            if (btn.flat) return btn.hovered ? Qt.rgba(1, 1, 1, 0.12) : "transparent"
            return btn.down ? Qt.rgba(1, 1, 1, 0.18)
                 : btn.hovered ? Qt.rgba(1, 1, 1, 0.13)
                 : Qt.rgba(1, 1, 1, 0.07)
        }
        border.width: (btn.flat || btn.primary) ? 0 : 1
        border.color: btn.hovered ? Qt.rgba(0.36, 0.88, 0.90, 0.45) : Qt.rgba(1, 1, 1, 0.12)
        Behavior on color { ColorAnimation { duration: 120 } }
    }

    contentItem: Text {
        id: label
        text: btn.text
        color: {
            if (!btn.enabled) return Qt.rgba(1, 1, 1, 0.28)
            if (btn.primary) return "#081016"
            return "#E9EFF7"
        }
        font.pixelSize: compact ? 11 : 12
        font.bold: btn.primary
        horizontalAlignment: Text.AlignHCenter
        verticalAlignment: Text.AlignVCenter
        elide: Text.ElideRight
    }
}
