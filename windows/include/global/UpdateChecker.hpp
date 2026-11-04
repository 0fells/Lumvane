#pragma once

#include <QByteArray>
#include <QString>

class QWidget;

namespace Lumvane::UpdateChecker {
    bool IsNewerVersion(const QString &candidate, const QString &current);
    QString ParseLatestVersion(const QByteArray &json);
    void Check(QWidget *parent);
}
