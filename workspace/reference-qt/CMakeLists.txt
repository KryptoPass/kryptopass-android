cmake_minimum_required(VERSION 3.22)
project(KryptoPassMobile VERSION 0.2.0 LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(Qt6 6.8 REQUIRED COMPONENTS Core Gui Qml Quick QuickControls2)
find_package(KF6Kirigami REQUIRED)
qt_standard_project_setup(REQUIRES 6.8)
qt_add_executable(kryptopass-mobile src/main.cpp src/AndroidBackend.cpp src/AndroidBackend.h)
qt_add_qml_module(kryptopass-mobile URI org.kryptopass.mobile VERSION 1.0
    QML_FILES qml/Main.qml qml/VaultPage.qml qml/EntryPage.qml
              qml/OrganizationPage.qml qml/UtilityPage.qml
              qml/KeyPage.qml qml/ToolsPage.qml qml/SettingsPage.qml qml/HistoryPage.qml
              qml/TypeChooserSheet.qml
              qml/FieldEditor.qml qml/ActionLink.qml qml/AppCard.qml
              qml/KindBadge.qml qml/FilterChip.qml qml/EntryCard.qml
              qml/ValueCard.qml qml/ActionRow.qml qml/AssistChip.qml
    RESOURCES android/assets/preview.json)
target_link_libraries(kryptopass-mobile PRIVATE Qt6::Quick Qt6::QuickControls2 KF6::Kirigami)
file(GLOB_RECURSE MOBILE_ICONS CONFIGURE_DEPENDS RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}" "icons/breeze/*")
qt_add_resources(kryptopass-mobile mobile-icons PREFIX / FILES ${MOBILE_ICONS})
file(GLOB_RECURSE FORM_CARD_SOURCES CONFIGURE_DEPENDS "qml/vendor/*.qml" "qml/vendor/*/qmldir")
qt_add_resources(kryptopass-mobile kde-formcard PREFIX /qt/qml/org/kryptopass/mobile/qml BASE qml FILES ${FORM_CARD_SOURCES})
qt_add_resources(kryptopass-mobile mobile-control-style PREFIX /qt/qml BASE style
    FILES style/KryptoPass/qmldir style/KryptoPass/Button.qml)
qt_add_resources(kryptopass-mobile mobile-kirigami-theme PREFIX /qt/qml/org/kde/kirigami/styles BASE style/kirigami
    FILES style/kirigami/KryptoPass/Theme.qml)
if(ANDROID)
    set_property(TARGET kryptopass-mobile APPEND PROPERTY QT_QML_IMPORT_PATH "${QML_IMPORT_PATH}")
    set_target_properties(kryptopass-mobile PROPERTIES
        QT_ANDROID_PACKAGE_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/android"
        QT_ANDROID_PACKAGE_NAME "org.kryptopass.android.preview"
        QT_ANDROID_APP_NAME "KryptoPass"
        QT_ANDROID_VERSION_NAME "${PROJECT_VERSION}-preview"
        QT_ANDROID_VERSION_CODE 2
        QT_ANDROID_MIN_SDK_VERSION 28
        QT_ANDROID_TARGET_SDK_VERSION 35
        QT_ANDROID_COMPILE_SDK_VERSION 36
        QT_ANDROID_SDK_BUILD_TOOLS_REVISION "35.0.0")
    if(OpenMP_omp_LIBRARY)
        set_property(TARGET kryptopass-mobile APPEND PROPERTY QT_ANDROID_EXTRA_LIBS "${OpenMP_omp_LIBRARY}")
    endif()
endif()
