import QtQuick

Rectangle {
    property real glassOpacity: 0.72
    property real borderOpacity: 0.14
    radius: 14
    color: Qt.rgba(0.06, 0.08, 0.12, glassOpacity)
    border.width: 1
    border.color: Qt.rgba(1, 1, 1, borderOpacity)
}
