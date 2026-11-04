#include "include/global/UpdateChecker.hpp"

#include "LumvaneVersion.h"

#include <QDesktopServices>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMessageBox>
#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QPushButton>
#include <QUrl>

namespace Lumvane::UpdateChecker {
namespace {
    constexpr auto API_URL = "https://api.github.com/repos/0fells/Lumvane/releases/latest";
    constexpr auto RELEASE_URL = "https://github.com/0fells/Lumvane/releases/latest";
    constexpr qint64 MAX_RESPONSE_BYTES = 1024 * 1024;

    QList<int> versionParts(QString version) {
        version = version.trimmed();
        if (version.startsWith('v', Qt::CaseInsensitive)) version.removeFirst();
        const auto suffix = version.indexOf('-');
        if (suffix >= 0) version.truncate(suffix);
        if (version.isEmpty()) return {};

        QList<int> parts;
        for (const auto &part : version.split('.')) {
            bool ok = false;
            const int value = part.toInt(&ok);
            if (!ok || value < 0) return {};
            parts.append(value);
        }
        return parts;
    }
}

bool IsNewerVersion(const QString &candidate, const QString &current) {
    auto candidateParts = versionParts(candidate);
    auto currentParts = versionParts(current);
    if (candidateParts.isEmpty() || currentParts.isEmpty()) return false;
    const qsizetype count = qMax(candidateParts.size(), currentParts.size());
    candidateParts.resize(count);
    currentParts.resize(count);
    for (qsizetype i = 0; i < count; ++i) {
        if (candidateParts[i] != currentParts[i]) return candidateParts[i] > currentParts[i];
    }
    return false;
}

QString ParseLatestVersion(const QByteArray &json) {
    QJsonParseError error;
    const auto document = QJsonDocument::fromJson(json, &error);
    if (error.error != QJsonParseError::NoError || !document.isObject()) return {};
    return document.object().value("tag_name").toString().trimmed();
}

void Check(QWidget *parent) {
    auto *manager = new QNetworkAccessManager(parent);
    manager->setTransferTimeout(10000);
    QNetworkRequest request(QUrl(QString::fromLatin1(API_URL)));
    request.setRawHeader("Accept", "application/vnd.github+json");
    request.setRawHeader("X-GitHub-Api-Version", "2022-11-28");
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::SameOriginRedirectPolicy);
    request.setHeader(QNetworkRequest::UserAgentHeader,
                      QStringLiteral("Lumvane/") + QStringLiteral(LUMVANE_VERSION));
    auto *reply = manager->get(request);
    QObject::connect(reply, &QNetworkReply::readyRead, reply, [reply] {
        if (reply->bytesAvailable() > MAX_RESPONSE_BYTES) reply->abort();
    });
    QObject::connect(reply, &QNetworkReply::finished, parent, [reply, manager, parent] {
        const auto error = reply->error();
        const auto data = reply->readAll();
        reply->deleteLater();
        manager->deleteLater();
        if (error != QNetworkReply::NoError || data.size() > MAX_RESPONSE_BYTES) return;

        const QString version = ParseLatestVersion(data);
        if (!IsNewerVersion(version, QStringLiteral(LUMVANE_VERSION))) return;

        QMessageBox message(QMessageBox::Information,
                            QObject::tr("Update available"),
                            QObject::tr("Lumvane %1 is available. Installed version: %2.")
                                .arg(version, QStringLiteral(LUMVANE_VERSION)),
                            QMessageBox::NoButton,
                            parent);
        auto *update = message.addButton(QObject::tr("Update"), QMessageBox::AcceptRole);
        message.addButton(QObject::tr("Later"), QMessageBox::RejectRole);
        message.setDefaultButton(update);
        message.exec();
        if (message.clickedButton() == update) QDesktopServices::openUrl(QUrl(QString::fromLatin1(RELEASE_URL)));
    });
}
}
