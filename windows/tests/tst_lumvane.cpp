#include <QApplication>
#include <QCheckBox>
#include <QComboBox>
#include <QDataStream>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLineEdit>
#include <QLocalServer>
#include <QLocalSocket>
#include <QMessageBox>
#include <QScopeGuard>
#include <QTemporaryDir>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimer>
#include <QUuid>
#include <QtTest>

#include <future>

#include "include/api/RPC.h"
#include "include/configs/generate.h"
#include "include/configs/sub/GroupUpdater.hpp"
#include "include/configs/sub/SubscriptionInfo.hpp"
#include "include/database/GroupsRepo.h"
#include "include/database/entities/RouteProfile.h"
#include "include/global/Configs.hpp"
#include "include/global/UpdateChecker.hpp"
#include "include/global/Utils.hpp"
#include "include/sys/Process.hpp"
#include "include/ui/profile/dialog_edit_profile.h"
#include "include/ui/profile/edit_wireguard.h"
#include "include/ui/setting/dialog_basic_settings.h"

namespace {
    void collectMismatches(const QJsonObject &expected, const QJsonObject &actual, const QString &path, QStringList &out) {
        for (auto it = expected.begin(); it != expected.end(); ++it) {
            const auto key = path.isEmpty() ? it.key() : path + "." + it.key();
            const auto have = actual.value(it.key());
            if (it->isObject() && have.isObject()) {
                collectMismatches(it->toObject(), have.toObject(), key, out);
            } else if (*it != have) {
                out << QString("%1: want %2, got %3").arg(key,
                    QString::fromUtf8(QJsonDocument(QJsonArray{*it}).toJson(QJsonDocument::Compact)),
                    QString::fromUtf8(QJsonDocument(QJsonArray{have}).toJson(QJsonDocument::Compact)));
            }
        }
    }

    QJsonValue lookup(const QJsonObject &root, const QString &dotted) {
        QJsonValue v = root;
        for (const auto &part : dotted.split('.')) {
            if (!v.isObject()) return {};
            v = v.toObject().value(part);
        }
        return v;
    }

    std::shared_ptr<Configs::Profile> parseOne(const QString &link) {
        Subscription::RawUpdater updater;
        updater.update(link);
        return updater.updated_order.size() == 1 ? updater.updated_order.first() : nullptr;
    }
}

class LumvaneTests : public QObject {
    Q_OBJECT

    QTemporaryDir dataDir;

private slots:
    void initTestCase() {
        QVERIFY(dataDir.isValid());
        QDir::setCurrent(dataDir.path());
        MW_show_log = [](const QString &) {};
        MW_notify = [](const QString &, const QString &) {};
        MW_dialog_message = [](MwMessage, const QStringList &) {};
        Configs::initDB(QDir(dataDir.path()).filePath("lumvane.db").toStdString());
    }

    void checkpointMakesDatabasePortable() {
        try {
            QTemporaryDir transferDir;
            QVERIFY(transferDir.isValid());
            const QString source = QDir(transferDir.path()).filePath("source.db");
            const QString copy = QDir(transferDir.path()).filePath("copy.db");

            {
                Configs::Database database(source.toStdString());
                database.execThrow("CREATE TABLE transfer_test (value INTEGER NOT NULL)");
                database.execThrow("INSERT INTO transfer_test VALUES (42)");
                database.Checkpoint();
                QVERIFY(QFile::copy(source, copy));
            }

            SQLite::Database transferred(copy.toStdString(), SQLite::OPEN_READONLY);
            QCOMPARE(transferred.execAndGet("SELECT value FROM transfer_test").getInt(), 42);
        } catch (const std::exception &e) {
            QFAIL(e.what());
        }
    }

    void updateVersionComparison() {
        using Lumvane::UpdateChecker::IsNewerVersion;
        QVERIFY(IsNewerVersion("v1.0.2", "1.0.1"));
        QVERIFY(IsNewerVersion("1.10.0", "1.9.9"));
        QVERIFY(IsNewerVersion("2.0", "1.99.99"));
        QVERIFY(!IsNewerVersion("1.0.1", "1.0.1"));
        QVERIFY(!IsNewerVersion("1.0.0", "1.0.1"));
        QVERIFY(!IsNewerVersion("invalid", "1.0.1"));
    }

    void updateReleaseParsing() {
        using Lumvane::UpdateChecker::ParseLatestVersion;
        QCOMPARE(ParseLatestVersion(R"({"tag_name":"v1.2.3"})"), QString("v1.2.3"));
        QVERIFY(ParseLatestVersion(R"({"name":"Lumvane"})").isEmpty());
        QVERIFY(ParseLatestVersion("not json").isEmpty());
    }

    void systemDnsShowsCoreError() {
        QLocalServer server;
        QVERIFY(server.listen(QUuid::createUuid().toString(QUuid::WithoutBraces)));
        API::Client client;
        auto socket = std::make_unique<QLocalSocket>();
        socket->connectToServer(server.serverName());
        QVERIFY(socket->waitForConnected(3000));
        QVERIFY(server.hasPendingConnections() || server.waitForNewConnection(3000));
        auto *peer = server.nextPendingConnection();
        client.Reconnect(socket.release());

        auto call = std::async(std::launch::async, [&client] {
            bool ok = false;
            const auto error = client.SetSystemDNS(&ok, true);
            return std::pair{ok, error};
        });
        const auto closePeer = qScopeGuard([peer] { peer->abort(); });
        const QByteArray method("SetSystemDNS");
        QTRY_VERIFY_WITH_TIMEOUT(peer->bytesAvailable() >= 4 + 2 + method.size() + 4 + 2, 3000);
        QDataStream request(peer->readAll());
        request.setByteOrder(QDataStream::LittleEndian);
        quint32 requestId = 0;
        quint16 methodLength = 0;
        request >> requestId >> methodLength;
        QByteArray receivedMethod(method.size(), Qt::Uninitialized);
        QCOMPARE(methodLength, method.size());
        QCOMPARE(request.readRawData(receivedMethod.data(), method.size()), method.size());
        QCOMPARE(receivedMethod, method);
        quint32 payloadLength = 0;
        request >> payloadLength;
        QCOMPARE(payloadLength, 2U);
        QByteArray payload(payloadLength, Qt::Uninitialized);
        QCOMPARE(request.readRawData(payload.data(), payload.size()), payload.size());
        QCOMPARE(payload.toHex(), QByteArray("0801"));

        const QByteArray reason("Default interface is unavailable");
        QByteArray frame;
        QDataStream response(&frame, QIODevice::WriteOnly);
        response.setByteOrder(QDataStream::LittleEndian);
        response << requestId << quint8(1) << quint32(reason.size());
        response.writeRawData(reason.constData(), reason.size());
        QCOMPARE(peer->write(frame), frame.size());
        peer->flush();
        QTRY_VERIFY_WITH_TIMEOUT(call.wait_for(std::chrono::milliseconds(0)) == std::future_status::ready, 3000);

        const auto [ok, error] = call.get();
        QVERIFY(!ok);
        QCOMPARE(error, QString::fromUtf8(reason));
    }

    void missingCoreReportsStartupFailureWithoutRestart() {
        Configs_sys::CoreProcess process(QDir(dataDir.path()).filePath("missing-core.exe"), "unused", false);
        QStringList log;
        MW_show_log = [&log](const QString &line) { log << line; };
        const auto restoreLog = qScopeGuard([] { MW_show_log = [](const QString &) {}; });
        const QSignalSpy errors(&process, &QProcess::errorOccurred);
        process.Start();
        QTRY_COMPARE_WITH_TIMEOUT(errors.size(), 1, 2000);
        QTest::qWait(250);
        QCOMPARE(errors.size(), 1);
        QCOMPARE(process.state(), QProcess::NotRunning);
        QCOMPARE(log.size(), 1);
        QVERIFY(log.first().startsWith("Core failed to start"));
    }

    void subscriptionKeepsProfilesAndDoesNotLogSecrets() {
        auto &settings = *Configs::dataManager->settingsRepo;
        const auto restoreSettings = qScopeGuard([&settings, clear = settings.sub_clear, proxy = settings.net_use_proxy] {
            settings.sub_clear = clear;
            settings.net_use_proxy = proxy;
            MW_show_log = [](const QString &) {};
        });
        settings.sub_clear = true;
        settings.net_use_proxy = false;
        QStringList log;
        MW_show_log = [&log](const QString &line) { log << line; };

        QTcpServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        connect(&server, &QTcpServer::newConnection, &server, [&server] {
            auto *socket = server.nextPendingConnection();
            connect(socket, &QTcpSocket::readyRead, socket, [socket] {
                if (!socket->peek(socket->bytesAvailable()).contains("\r\n\r\n")) return;
                const bool missing = socket->readAll().startsWith("GET /missing?");
                const QByteArray body = missing ? "dummy-response-token" : "No content today";
                const QByteArray status = missing ? "404 Not Found" : "200 OK";
                socket->write("HTTP/1.1 " + status + "\r\nConnection: close\r\nContent-Length: "
                              + QByteArray::number(body.size()) + "\r\n\r\n" + body);
                socket->disconnectFromHost();
            });
        });
        const auto base = QString("http://127.0.0.1:%1").arg(server.serverPort());
        auto group = Configs::GroupsRepo::NewGroup();
        group->name = "Subscription fixture";
        group->url = base + "/empty";
        QVERIFY(Configs::dataManager->groupsRepo->AddGroup(group));
        const auto removeGroup = qScopeGuard([id = group->id] { Configs::dataManager->groupsRepo->DeleteGroup(id); });
        auto old = parseOne("trojan://pw@192.0.2.1:443#Old");
        QVERIFY(old != nullptr);
        QVERIFY(Configs::dataManager->profilesRepo->AddProfile(old, group->id));
        const auto lastUpdate = group->sub_last_update;

        Subscription::GroupUpdater updater;
        updater.Update(group->url, group->id);
        QVERIFY(Configs::dataManager->profilesRepo->GetProfile(old->id) != nullptr);
        QCOMPARE(group->sub_last_update, lastUpdate);
        QVERIFY(log.join('\n').contains("The subscription contains no supported profiles."));

        updater.Update(base + "/missing?token=dummy-subscription-token", -1, true);
        const auto messages = log.join('\n');
        QVERIFY(messages.contains("HTTP 404"));
        QVERIFY(!messages.contains("dummy-subscription-token"));
        QVERIFY(!messages.contains("dummy-response-token"));
    }

    void basicSettingsKeepsNumericFieldsCompactAndUrlsWide() {
        auto &randomPort = Configs::dataManager->settingsRepo->random_inbound_port;
        const auto restoreSetting = qScopeGuard([&randomPort, previous = randomPort] { randomPort = previous; });
        randomPort = true;
        DialogBasicSettings dialog;
        dialog.resize(780, dialog.sizeHint().height());
        dialog.show();
        const auto field = [&dialog](const char *name) { return dialog.findChild<QLineEdit *>(name); };
        auto *port = field("inbound_socks_port");
        auto *random = dialog.findChild<QCheckBox *>("random_listen_port");
        auto *downloadUrl = field("simple_down_url");
        auto *latencyUrl = field("test_latency_url");
        QVERIFY(port && random && downloadUrl && latencyUrl);
        QVERIFY(!port->isEnabled());
        random->setChecked(false);
        QVERIFY(port->isEnabled());
        for (const auto *name : {"inbound_socks_port", "test_timeout", "test_concurrent", "url_timeout"}) {
            const auto *widget = field(name);
            QVERIFY(widget && widget->isVisible());
            QVERIFY(widget->width() <= 88);
        }
        QCOMPARE(downloadUrl->x(), latencyUrl->x());
        QCOMPARE(downloadUrl->width(), latencyUrl->width());
        QVERIFY(downloadUrl->width() > dialog.width() * 3 / 4);
    }

    void sharedShareLinkVectors() {
        QFile file(QStringLiteral(LUMVANE_TESTDATA_DIR "/share-links.json"));
        QVERIFY2(file.open(QIODevice::ReadOnly), qPrintable(file.fileName()));
        const auto vectors = QJsonDocument::fromJson(file.readAll()).array();
        QVERIFY(!vectors.isEmpty());

        QStringList failures;
        for (const auto &item : vectors) {
            const auto v = item.toObject();
            const auto name = v["name"].toString();
            auto ent = parseOne(v["link"].toString());
            if (!ent) {
                failures << name + ": link not parsed";
                continue;
            }
            const bool wantXray = v["engine"].toString() == "xray";
            const bool isXray = ent->type == "xrayvless";
            if (wantXray != isXray) {
                failures << QString("%1: profile type %2, want Xray = %3").arg(name, ent->type, wantXray ? "true" : "false");
                continue;
            }
            if (wantXray) continue;
            const auto out = ent->outbound->Build().object;
            QStringList mismatches;
            collectMismatches(v["expect"].toObject(), out, "", mismatches);
            for (const auto &m : mismatches) failures << name + ": " + m;
            for (const auto &path : v["absent"].toArray()) {
                if (!lookup(out, path.toString()).isUndefined()) failures << name + ": " + path.toString() + " must be absent";
            }
        }
        QVERIFY2(failures.isEmpty(), qPrintable(failures.join('\n')));
    }

    void clashHysteria2KeepsHopInterval() {
        Subscription::RawUpdater updater;
        updater.updateClash(QStringLiteral(
            "proxies:\n"
            "  - name: hy\n"
            "    type: hysteria2\n"
            "    server: 192.0.2.55\n"
            "    port: 443\n"
            "    password: pw\n"
            "    ports: 20000-30000\n"
            "    hop-interval: 30\n"
            "    obfs: salamander\n"
            "    obfs-password: o\n"
            "    sni: example.com\n"));
        QCOMPARE(updater.updated_order.size(), 1);
        const auto out = updater.updated_order.first()->outbound->Build().object;
        QCOMPARE(out["type"].toString(), QString("hysteria2"));
        QCOMPARE(out["hop_interval"].toString(), QString("30s"));
        QCOMPARE(out["server_ports"].toArray().first().toString(), QString("20000:30000"));
        QCOMPARE(out["password"].toString(), QString("pw"));
    }

    void hysteria1ImportsOldAndNewWindowNames() {
        for (const auto &json : {
                 QStringLiteral(R"({"type":"hysteria","tag":"o","server":"192.0.2.24","server_port":443,"auth_str":"a","recv_window_conn":300,"recv_window":150,"disable_mtu_discovery":true})"),
                 QStringLiteral(R"({"type":"hysteria","tag":"n","server":"192.0.2.24","server_port":443,"auth_str":"a","connection_receive_window":300,"stream_receive_window":150,"disable_path_mtu_discovery":true})"),
             }) {
            auto ent = Configs::ProfilesRepo::NewProfile("hysteria");
            QVERIFY(ent->outbound->ParseFromJson(QJsonDocument::fromJson(json.toUtf8()).object()));
            const auto out = ent->outbound->Build().object;
            QCOMPARE(out["connection_receive_window"].toInt(), 300);
            QCOMPARE(out["stream_receive_window"].toInt(), 150);
            QCOMPARE(out["disable_path_mtu_discovery"].toBool(), true);
            QVERIFY(!out.contains("recv_window"));
            QVERIFY(!out.contains("recv_window_conn"));
            QVERIFY(!out.contains("disable_mtu_discovery"));
        }
    }

    void trustTunnelKeepsSpoofOverTcp() {
        auto ent = parseOne(QStringLiteral("tt://user:pw@192.0.2.20:443?sni=example.com&tls_spoof=decoy.example.com#tt"));
        QVERIFY(ent);
        const auto out = ent->outbound->Build().object;
        QCOMPARE(out["tls"].toObject()["spoof"].toString(), QString("decoy.example.com"));
    }

    void amnezia31ImportBuildAndExportRoundTrip() {
        const auto conf = QStringLiteral(
            "[Interface]\n"
            "PrivateKey = TEST_PRIVATE_KEY\n"
            "Address = 203.0.113.2/32\n"
            "Jc = 4\n"
            "Jmin = 40\n"
            "Jmax = 70\n"
            "RandomTrailers = on\n"
            "DisableCookies = on\n"
            "\n"
            "[Peer]\n"
            "PublicKey = TEST_PUBLIC_KEY\n"
            "Endpoint = 203.0.113.31:51820\n"
            "AllowedIPs = 0.0.0.0/0, ::/0\n");

        auto ent = parseOne(conf);
        QVERIFY(ent);
        const auto wg = ent->Wireguard();
        QVERIFY(wg);
        QVERIFY(wg->enable_amnezia);
        QVERIFY(wg->random_trailers);
        QVERIFY(wg->disable_cookies);
        QCOMPARE(wg->DisplayType(), QString("AmneziaWG"));

        const auto built = wg->Build().object;
        const auto awg = built["amnezia_wg"].toObject();
        QCOMPARE(awg["random_trailers"].toBool(), true);
        QCOMPARE(awg["disable_cookies"].toBool(), true);

        auto fromLink = parseOne(wg->ExportToLink());
        QVERIFY(fromLink);
        QVERIFY(fromLink->Wireguard()->random_trailers);
        QVERIFY(fromLink->Wireguard()->disable_cookies);

        auto fromJson = Configs::ProfilesRepo::NewProfile("wireguard");
        QVERIFY(fromJson->outbound->ParseFromJson(wg->ExportToJson()));
        QVERIFY(fromJson->Wireguard()->random_trailers);
        QVERIFY(fromJson->Wireguard()->disable_cookies);
    }

    void amnezia31PersistsInDatabase() {
        auto ent = parseOne(QStringLiteral(
            "[Interface]\nPrivateKey = TEST_PRIVATE_KEY\nAddress = 203.0.113.2/32\n"
            "Jc = 1\nRandomTrailers = on\nDisableCookies = on\n"
            "[Peer]\nPublicKey = TEST_PUBLIC_KEY\nEndpoint = 203.0.113.32:51820\n"));
        QVERIFY(ent);
        const auto groups = Configs::dataManager->groupsRepo->GetAllGroupIds();
        QVERIFY(!groups.isEmpty());
        QVERIFY(Configs::dataManager->profilesRepo->AddProfile(ent, groups.first()));
        const int id = ent->id;
        ent.reset();

        auto loaded = Configs::dataManager->profilesRepo->GetProfile(id);
        QVERIFY(loaded);
        QVERIFY(loaded->Wireguard()->random_trailers);
        QVERIFY(loaded->Wireguard()->disable_cookies);
    }

    void amnezia31EditorFeedsCoreConfig() {
        auto ent = Configs::ProfilesRepo::NewProfile("wireguard");
        auto wg = ent->Wireguard();
        wg->enable_amnezia = true;
        wg->private_key = "TEST_PRIVATE_KEY";
        wg->peer->public_key = "TEST_PUBLIC_KEY";
        wg->peer->address = "203.0.113.33";
        wg->peer->port = 51820;

        EditWireguard editor;
        editor.onStart(ent);
        auto randomTrailers = editor.findChild<QCheckBox *>("random_trailers");
        auto disableCookies = editor.findChild<QCheckBox *>("disable_cookies");
        QVERIFY(randomTrailers);
        QVERIFY(disableCookies);
        randomTrailers->setChecked(true);
        disableCookies->setChecked(true);
        QVERIFY(editor.onEnd());

        const auto awg = wg->Build().object["amnezia_wg"].toObject();
        QCOMPARE(awg["random_trailers"].toBool(), true);
        QCOMPARE(awg["disable_cookies"].toBool(), true);
    }

    void amnezia31RejectsInvalidFlagsAndKeepsOldProfiles() {
        const auto prefix = QStringLiteral(
            "[Interface]\nPrivateKey = TEST_PRIVATE_KEY\nAddress = 203.0.113.2/32\n");
        const auto peer = QStringLiteral(
            "[Peer]\nPublicKey = TEST_PUBLIC_KEY\nEndpoint = 203.0.113.34:51820\n");
        QVERIFY(!parseOne(prefix + "RandomTrailers = sometimes\n" + peer));
        QVERIFY(!parseOne(prefix + "DisableCookies = sometimes\n" + peer));

        auto oldAwg = parseOne(prefix + "Jc = 3\nJmin = 40\nJmax = 60\n" + peer);
        QVERIFY(oldAwg);
        QVERIFY(oldAwg->Wireguard()->enable_amnezia);
        QVERIFY(!oldAwg->Wireguard()->random_trailers);
        QVERIFY(!oldAwg->Wireguard()->disable_cookies);

        auto plainWg = parseOne(prefix + peer);
        QVERIFY(plainWg);
        QVERIFY(!plainWg->Wireguard()->enable_amnezia);
        QCOMPARE(plainWg->Wireguard()->DisplayType(), QString("WireGuard"));
        QVERIFY(!plainWg->Wireguard()->Build().object.contains("amnezia_wg"));
    }

    void amneziaProfileTypeEnablesPreset() {
        const auto groups = Configs::dataManager->groupsRepo->GetAllGroupIds();
        QVERIFY(!groups.isEmpty());

        DialogEditProfile dialog("wireguard", groups.first());
        auto type = dialog.findChild<QComboBox *>("type");
        QVERIFY(type);
        const int amneziaIndex = type->findData("amneziawg");
        QVERIFY(amneziaIndex >= 0);
        QCOMPARE(type->itemText(amneziaIndex), QString("AmneziaWG"));

        type->setCurrentIndex(amneziaIndex);
        auto enableAmnezia = dialog.findChild<QCheckBox *>("enable_amnezia");
        QVERIFY(enableAmnezia);
        QVERIFY(enableAmnezia->isChecked());
    }

    void routeShareLinkRoundTrip() {
        Configs::RouteProfile source;
        source.name = "Shared";
        source.defaultOutboundID = Configs::directID;
        auto ports = std::make_shared<Configs::RouteRule>();
        ports->name = "ports";
        ports->ip_version = "4";
        ports->port = {"443", "8443"};
        ports->source_port = {"1000"};
        ports->domain_suffix = {"example.com"};
        ports->outboundID = Configs::proxyID;
        ports->override_port = "8080";
        auto reject = std::make_shared<Configs::RouteRule>();
        reject->name = "reject";
        reject->action = "reject";
        reject->rejectMethod = "drop";
        reject->domain = {"ads.example.com"};
        auto warp = std::make_shared<Configs::RouteRule>();
        warp->name = "warp";
        warp->domain = {"warp.example.com"};
        warp->outboundID = Configs::warpBypassID;
        source.Rules << ports << reject << warp;

        const auto link = source.ToShareLink();
        QVERIFY(link.startsWith("lumvane://route/"));
        QString fatal, warnings;
        bool oldArray = false;
        auto parsed = Configs::RouteProfile::FromShareInput(link, &fatal, &warnings, &oldArray);
        QVERIFY2(parsed, qPrintable(fatal));
        QCOMPARE(parsed->name, QString("Shared"));
        QCOMPARE(parsed->defaultOutboundID, int(Configs::directID));
        QCOMPARE(parsed->Rules.size(), 3);
        QCOMPARE(parsed->Rules[2]->outboundID, int(Configs::warpBypassID));
        const auto p = parsed->Rules[0];
        QCOMPARE(p->ip_version, QString("4"));
        QCOMPARE(p->port, QStringList({"443", "8443"}));
        QCOMPARE(p->source_port, QStringList({"1000"}));
        QCOMPARE(p->override_port, QString("8080"));
        QCOMPARE(p->outboundID, int(Configs::proxyID));
        QCOMPARE(parsed->Rules[1]->action, QString("reject"));
        QCOMPARE(parsed->Rules[1]->rejectMethod, QString("drop"));
    }

    void sharedRouteShareVector() {
        QFile file(QStringLiteral(LUMVANE_TESTDATA_DIR "/route-share.json"));
        QVERIFY(file.open(QIODevice::ReadOnly));
        QString fatal, warnings;
        bool oldArray = false;
        auto r = Configs::RouteProfile::FromShareInput(QString::fromUtf8(file.readAll()), &fatal, &warnings, &oldArray);
        QVERIFY2(r, qPrintable(fatal));
        QCOMPARE(r->name, QString("Shared"));
        QCOMPARE(r->defaultOutboundID, int(Configs::directID));
        QCOMPARE(r->Rules.size(), 4);
        QCOMPARE(r->Rules[0]->ip_version, QString("4"));
        QCOMPARE(r->Rules[0]->port, QStringList({"443", "8443"}));
        QCOMPARE(r->Rules[0]->source_port, QStringList({"1000"}));
        QCOMPARE(r->Rules[0]->override_port, QString("8080"));
        QCOMPARE(r->Rules[0]->outboundID, int(Configs::proxyID));
        QCOMPARE(r->Rules[1]->rejectMethod, QString("drop"));
        QCOMPARE(r->Rules[2]->type, int(Configs::simpleAddressBypass));
        QCOMPARE(r->Rules[2]->rule_set, QStringList({"geosite-category-ads-all"}));
        QCOMPARE(r->Rules[2]->outboundID, int(Configs::directID));
        QCOMPARE(r->Rules[3]->outboundID, int(Configs::proxyID));
        QVERIFY(warnings.contains("Missing Server"));
    }

    void subscriptionWarnings() {
        using Subscription::SubscriptionInfo;
        const long long now = 1000000000LL;
        const long long day = 24 * 3600;
        QCOMPARE(SubscriptionInfo::Parse("").GetWarning(now), SubscriptionInfo::None);
        QCOMPARE(SubscriptionInfo::Parse(QString("upload=1; download=2; total=100; expire=%1").arg(now + 10 * day)).GetWarning(now), SubscriptionInfo::None);
        QCOMPARE(SubscriptionInfo::Parse(QString("expire=%1").arg(now - 1)).GetWarning(now), SubscriptionInfo::Expired);
        QCOMPARE(SubscriptionInfo::Parse(QString("expire=%1").arg(now + 2 * day)).GetWarning(now), SubscriptionInfo::ExpiresSoon);
        QCOMPARE(SubscriptionInfo::Parse("upload=40; download=50; total=100").GetWarning(now), SubscriptionInfo::QuotaLow);
        QCOMPARE(SubscriptionInfo::Parse("download=100; total=100").GetWarning(now), SubscriptionInfo::QuotaUsedUp);
        const auto big = SubscriptionInfo::Parse("upload=455727941; download=6174315083; total=1073741824000; expire=1709251200");
        QCOMPARE(big.used(), 455727941LL + 6174315083LL);
        QVERIFY(!SubscriptionInfo::Parse("upload=95; total=100").WarningText(now).isEmpty());
    }

    void fullConfigForProfile() {
        auto ent = parseOne(QStringLiteral("trojan://secret@192.0.2.13:443?security=tls&sni=example.com#tr"));
        QVERIFY(ent);
        const auto groups = Configs::dataManager->groupsRepo->GetAllGroupIds();
        QVERIFY(!groups.isEmpty());
        QVERIFY(Configs::dataManager->profilesRepo->AddProfile(ent, groups.first()));
        const auto res = Configs::BuildSingBoxConfig(ent);
        QVERIFY2(res->error.isEmpty(), qPrintable(res->error));
        const auto cfg = res->coreConfig;
        QVERIFY(cfg.contains("dns"));
        QVERIFY(cfg.contains("route"));
        bool hasProxy = false;
        for (const auto &o : cfg["outbounds"].toArray()) {
            const auto ob = o.toObject();
            if (ob["type"].toString() == "trojan" && ob["server"].toString() == "192.0.2.13") hasProxy = true;
        }
        QVERIFY2(hasProxy, "the trojan profile is missing from the outbounds");
        bool hasMixed = false;
        for (const auto &i : cfg["inbounds"].toArray()) {
            if (i.toObject()["type"].toString() == "mixed") hasMixed = true;
        }
        QVERIFY(hasMixed);
    }

    void systemDnsHasDedicatedRouteBeforeUserRules() {
        auto &enabled = Configs::dataManager->settingsRepo->enable_dns_server;
        const auto restore = qScopeGuard([&enabled, previous = enabled] { enabled = previous; });
        enabled = true;
        auto ent = parseOne("trojan://pw@192.0.2.13:443#dns-fixture");
        QVERIFY(ent);
        const auto groupIds = Configs::dataManager->groupsRepo->GetAllGroupIds();
        QVERIFY(!groupIds.isEmpty());
        QVERIFY(Configs::dataManager->profilesRepo->AddProfile(ent, groupIds.first()));
        const auto res = Configs::BuildSingBoxConfig(ent);
        QVERIFY2(res->error.isEmpty(), qPrintable(res->error));
        const auto rules = res->coreConfig["route"].toObject()["rules"].toArray();
        QVERIFY(!rules.isEmpty());
        const QJsonObject expected{{"inbound", "hijack-dns"}, {"action", "hijack-dns"}};
        QCOMPARE(rules.first().toObject(), expected);
    }
};

int main(int argc, char *argv[]) {
    if (qEnvironmentVariableIsEmpty("QT_QPA_PLATFORM")) qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    static QStringList modalMessages;
    QTimer modalWatch;
    QObject::connect(&modalWatch, &QTimer::timeout, [] {
        if (auto box = qobject_cast<QMessageBox *>(QApplication::activeModalWidget())) {
            modalMessages << box->windowTitle() + ": " + box->text();
            box->reject();
        }
    });
    modalWatch.start(50);
    LumvaneTests tests;
    const int failed = QTest::qExec(&tests, argc, argv);
    for (const auto &m : modalMessages) fprintf(stderr, "unexpected message box: %s\n", qPrintable(m));
    return failed ? failed : static_cast<int>(modalMessages.size());
}

#include "tst_lumvane.moc"
