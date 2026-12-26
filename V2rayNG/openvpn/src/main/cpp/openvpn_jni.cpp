// JNI boundary between the OpenVPN 3 core and com.hardvpn.openvpn.OpenVpnClient.
//
// The core calls back on the thread that runs connect(), which is a Java thread, so callbacks
// can use its JNIEnv directly. Core log lines are dropped: they contain addresses.

#include <jni.h>

#include <memory>
#include <string>

#include <ovpncli.hpp>

namespace {

using namespace openvpn;

JavaVM *g_vm = nullptr;

struct Methods
{
    jmethodID event;
    jmethodID protect;
    jmethodID tunNew;
    jmethodID tunAddress;
    jmethodID tunRoute;
    jmethodID tunExcludeRoute;
    jmethodID tunDns;
    jmethodID tunSearchDomain;
    jmethodID tunMtu;
    jmethodID tunEstablish;
} g_methods;

std::string to_string(JNIEnv *env, jbyteArray bytes)
{
    if (!bytes)
        return {};
    std::string out(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte *>(out.data()));
    return out;
}

class Client : public ClientAPI::OpenVPNClient
{
  public:
    Client(JNIEnv *env, jobject callback)
        : callback_(env->NewGlobalRef(callback))
    {
    }

    ~Client() override
    {
        if (JNIEnv *e = env())
            e->DeleteGlobalRef(callback_);
    }

    // The core refers to these from its own thread only while connect() runs.
    bool socket_protect(openvpn_io::detail::socket_type socket, std::string, bool) override
    {
        return call(g_methods.protect, static_cast<jint>(socket));
    }

    bool tun_builder_new() override
    {
        return call(g_methods.tunNew);
    }

    bool tun_builder_set_remote_address(const std::string &, bool) override
    {
        return true;
    }

    bool tun_builder_add_address(const std::string &address, int prefix, const std::string &, bool, bool) override
    {
        return call_text(g_methods.tunAddress, address, prefix);
    }

    // With route emulation the core turns exclusions into plain routes before calling us.
    bool tun_builder_reroute_gw(bool ipv4, bool ipv6, unsigned int) override
    {
        return (!ipv4 || call_text(g_methods.tunRoute, "0.0.0.0", 0))
               && (!ipv6 || call_text(g_methods.tunRoute, "::", 0));
    }

    bool tun_builder_add_route(const std::string &address, int prefix, int, bool) override
    {
        return call_text(g_methods.tunRoute, address, prefix);
    }

    bool tun_builder_exclude_route(const std::string &address, int prefix, int, bool) override
    {
        return call_text(g_methods.tunExcludeRoute, address, prefix);
    }

    bool tun_builder_set_dns_options(const DnsOptions &dns) override
    {
        for (const auto &server : dns.servers)
        {
            for (const auto &address : server.second.addresses)
            {
                if (!call_text(g_methods.tunDns, address.address, 0))
                    return false;
            }
        }
        for (const auto &domain : dns.search_domains)
        {
            if (!call_text(g_methods.tunSearchDomain, domain.domain, 0))
                return false;
        }
        return true;
    }

    bool tun_builder_set_mtu(int mtu) override
    {
        return call(g_methods.tunMtu, static_cast<jint>(mtu));
    }

    bool tun_builder_set_session_name(const std::string &) override
    {
        return true;
    }

    int tun_builder_establish() override
    {
        JNIEnv *e = env();
        const jint fd = e->CallIntMethod(callback_, g_methods.tunEstablish);
        return cleared(e) ? fd : -1;
    }

    bool pause_on_connection_timeout() override
    {
        return false;
    }

    void event(const ClientAPI::Event &event) override
    {
        JNIEnv *e = env();
        // Only the fixed event name crosses the boundary; event.info can hold addresses.
        jstring name = e->NewStringUTF(event.name.c_str());
        e->CallVoidMethod(callback_, g_methods.event, name, static_cast<jboolean>(event.fatal));
        cleared(e);
        e->DeleteLocalRef(name);
    }

    void acc_event(const ClientAPI::AppCustomControlMessageEvent &) override
    {
    }
    void log(const ClientAPI::LogInfo &) override
    {
    }
    void external_pki_cert_request(ClientAPI::ExternalPKICertRequest &request) override
    {
        request.error = true;
    }
    void external_pki_sign_request(ClientAPI::ExternalPKISignRequest &request) override
    {
        request.error = true;
    }

  private:
    static JNIEnv *env()
    {
        JNIEnv *e = nullptr;
        g_vm->GetEnv(reinterpret_cast<void **>(&e), JNI_VERSION_1_6);
        return e;
    }

    // A Java exception must not stay pending while the core keeps running.
    static bool cleared(JNIEnv *e)
    {
        if (!e->ExceptionCheck())
            return true;
        e->ExceptionClear();
        return false;
    }

    template <typename... Args>
    bool call(jmethodID method, Args... args)
    {
        JNIEnv *e = env();
        const jboolean result = e->CallBooleanMethod(callback_, method, args...);
        return cleared(e) && result;
    }

    bool call_text(jmethodID method, const std::string &text, int number)
    {
        JNIEnv *e = env();
        // Server-pushed text; anything but printable ASCII is not a valid address or domain.
        for (const char c : text)
        {
            if (c < 0x20 || c > 0x7e)
                return false;
        }
        jstring value = e->NewStringUTF(text.c_str());
        const jboolean result = e->CallBooleanMethod(callback_, method, value, static_cast<jint>(number));
        const bool ok = cleared(e) && result;
        e->DeleteLocalRef(value);
        return ok;
    }

    jobject callback_;
};

Client *client(jlong handle)
{
    return reinterpret_cast<Client *>(handle);
}

jlong native_create(JNIEnv *env, jclass, jobject callback)
{
    return reinterpret_cast<jlong>(new Client(env, callback));
}

// Blocks until the session ends. Returns false when it ended with an error.
jboolean native_run(JNIEnv *env, jclass, jlong handle, jbyteArray profile, jbyteArray username, jbyteArray password)
{
    try
    {
        ClientAPI::Config config;
        config.content = to_string(env, profile);
        config.guiVersion = "HardVPN";
        // Keeps the interface, and so the protection, while the core reconnects.
        config.tunPersist = true;
        config.googleDnsFallback = true;
        config.tlsVersionMinOverride = "tls_1_2";
        // Public servers still offer AES-CBC only. Broken ciphers (BF, DES) stay disabled.
        config.enableNonPreferredDCAlgorithms = true;

        ClientAPI::EvalConfig eval = client(handle)->eval_config(config);
        if (!eval.error && eval.externalPki)
        {
            // No client certificate in the profile: the server authenticates by password only.
            config.disableClientCert = true;
            eval = client(handle)->eval_config(config);
        }
        if (eval.error)
            return JNI_FALSE;
        if (!eval.autologin)
        {
            ClientAPI::ProvideCreds creds;
            creds.username = to_string(env, username);
            creds.password = to_string(env, password);
            if (client(handle)->provide_creds(creds).error)
                return JNI_FALSE;
        }
        return client(handle)->connect().error ? JNI_FALSE : JNI_TRUE;
    }
    catch (const std::exception &)
    {
        return JNI_FALSE;
    }
}

void native_stop(JNIEnv *, jclass, jlong handle)
{
    client(handle)->stop();
}

void native_pause(JNIEnv *, jclass, jlong handle)
{
    client(handle)->pause("no network");
}

void native_resume(JNIEnv *, jclass, jlong handle)
{
    client(handle)->resume();
}

void native_reconnect(JNIEnv *, jclass, jlong handle)
{
    client(handle)->reconnect(0);
}

jlongArray native_traffic(JNIEnv *env, jclass, jlong handle)
{
    const ClientAPI::TransportStats stats = client(handle)->transport_stats();
    const jlong values[] = {stats.bytesIn, stats.bytesOut};
    jlongArray out = env->NewLongArray(2);
    if (out)
        env->SetLongArrayRegion(out, 0, 2, values);
    return out;
}

void native_destroy(JNIEnv *, jclass, jlong handle)
{
    delete client(handle);
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *)
{
    g_vm = vm;
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;

    jclass callback = env->FindClass("com/hardvpn/openvpn/OpenVpnClient$Callback");
    jclass owner = env->FindClass("com/hardvpn/openvpn/OpenVpnClient");
    if (!callback || !owner)
        return JNI_ERR;

    g_methods = {
        env->GetMethodID(callback, "onEvent", "(Ljava/lang/String;Z)V"),
        env->GetMethodID(callback, "protect", "(I)Z"),
        env->GetMethodID(callback, "tunNew", "()Z"),
        env->GetMethodID(callback, "tunAddress", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunRoute", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunExcludeRoute", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunDns", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunSearchDomain", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunMtu", "(I)Z"),
        env->GetMethodID(callback, "tunEstablish", "()I"),
    };
    if (env->ExceptionCheck())
        return JNI_ERR;

    const JNINativeMethod natives[] = {
        {"nativeCreate", "(Lcom/hardvpn/openvpn/OpenVpnClient$Callback;)J", reinterpret_cast<void *>(native_create)},
        {"nativeRun", "(J[B[B[B)Z", reinterpret_cast<void *>(native_run)},
        {"nativeStop", "(J)V", reinterpret_cast<void *>(native_stop)},
        {"nativePause", "(J)V", reinterpret_cast<void *>(native_pause)},
        {"nativeResume", "(J)V", reinterpret_cast<void *>(native_resume)},
        {"nativeReconnect", "(J)V", reinterpret_cast<void *>(native_reconnect)},
        {"nativeTraffic", "(J)[J", reinterpret_cast<void *>(native_traffic)},
        {"nativeDestroy", "(J)V", reinterpret_cast<void *>(native_destroy)},
    };
    if (env->RegisterNatives(owner, natives, sizeof(natives) / sizeof(natives[0])) != JNI_OK)
        return JNI_ERR;
    return JNI_VERSION_1_6;
}
