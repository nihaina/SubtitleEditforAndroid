// Build with QAIRT 2.40.0.251030 and the Android NDK. Only the QNN edition ships this library.
#include <QnnInterface.h>
#include <System/QnnSystemInterface.h>
#include <HTP/QnnHtpDevice.h>
#include <HTP/QnnHtpGraph.h>
#include <HTP/QnnHtpPerfInfrastructure.h>
#include <QnnWrapperUtils.hpp>
#include <jni.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void check(bool ok, const char* reason) {
    if (!ok) throw std::runtime_error(reason);
}

template<class Provider, class GetProviders>
const Provider& provider(const char* library, const char* symbol) {
    // The runtime may receive asynchronous FastRPC callbacks after context teardown.
    static void* handle = dlopen(library, RTLD_NOW | RTLD_LOCAL);
    check(handle, library);
    auto get = reinterpret_cast<GetProviders>(dlsym(handle, symbol));
    const Provider** providers = nullptr;
    uint32_t count = 0;
    check(get && get(&providers, &count) == QNN_SUCCESS && count && providers && providers[0], symbol);
    return *providers[0];
}

struct Encoder {
    QNN_INTERFACE_VER_TYPE api{};
    Qnn_BackendHandle_t backend = nullptr;
    Qnn_DeviceHandle_t device = nullptr;
    Qnn_ContextHandle_t context = nullptr;
    Qnn_GraphHandle_t graph = nullptr;
    QnnHtpDevice_PerfInfrastructure_t* power = nullptr;
    uint32_t powerId = 0;
    std::array<Qnn_Tensor_t,3> inputs{};
    Qnn_Tensor_t output{};
    // SenseVoice includes four prompt positions, and its CTC projection runs on HTP.
    const int rows, width;
    const char* graphName;
    std::vector<float> bias, valid, features;
    explicit Encoder(int seconds = 0)
        : rows(seconds == 5 ? 87 : seconds == 8 ? 137 : seconds == 10 ? 171 : 133),
          width(seconds ? 25055 : 512), graphName(seconds ? "svmask" : "funmask"),
          bias(rows), valid(rows), features(rows * 560) {
        check(!seconds || seconds == 5 || seconds == 8 || seconds == 10, "Invalid HTP window");
    }

    ~Encoder() {
        if (context) api.contextFree(context, nullptr);
        if (power) power->destroyPowerConfigId(powerId);
        if (device) api.deviceFree(device);
        if (backend) api.backendFree(backend);
    }

    void performanceMode() {
        QnnDevice_Infrastructure_t infra = nullptr;
        if (!api.deviceGetInfrastructure || api.deviceGetInfrastructure(&infra) != QNN_SUCCESS || !infra) return;
        auto* perf = &static_cast<QnnHtpDevice_Infrastructure_t*>(infra)->perfInfra;
        if (!perf->createPowerConfigId || !perf->destroyPowerConfigId || !perf->setPowerConfig ||
            perf->createPowerConfigId(0, 0, &powerId) != QNN_SUCCESS) return;
        power = perf;
        QnnHtpPerfInfrastructure_PowerConfig_t config{};
        config.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_DCVS_V3;
        auto& dcvs = config.dcvsV3Config;
        dcvs.contextId = powerId;
        dcvs.setDcvsEnable = 1;
        dcvs.dcvsEnable = 0;
        dcvs.powerMode = QNN_HTP_PERF_INFRASTRUCTURE_POWERMODE_PERFORMANCE_MODE;
        dcvs.setSleepLatency = 1;
        dcvs.sleepLatency = 40;
        dcvs.setBusParams = dcvs.setCoreParams = 1;
        dcvs.busVoltageCornerMin = dcvs.busVoltageCornerTarget = dcvs.busVoltageCornerMax =
            DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.coreVoltageCornerMin = dcvs.coreVoltageCornerTarget = dcvs.coreVoltageCornerMax =
            DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        QnnHtpPerfInfrastructure_PowerConfig_t poll{}, latency{};
        poll.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_RPC_POLLING_TIME;
        poll.rpcPollingTimeConfig = 9999;
        latency.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_RPC_CONTROL_LATENCY;
        latency.rpcControlLatencyConfig = 100;
        const QnnHtpPerfInfrastructure_PowerConfig_t* settings[] = {&config, &poll, &latency, nullptr};
        perf->setPowerConfig(powerId, settings);
    }

    // Copy the IDs into owned descriptors. The metadata pointers expire with the system context.
    template<size_t N>
    static void bind(Qnn_Tensor_t& target, const Qnn_Tensor_t* list, size_t count,
                     const char* name, uint32_t (&dims)[N], float* data) {
        check(list, "Missing QNN tensors");
        for (size_t i=0; i<count; ++i) {
            const auto& tensor = list[i];
            check(tensor.version == QNN_TENSOR_VERSION_1 || tensor.version == QNN_TENSOR_VERSION_2,
                  "Unknown QNN tensor descriptor");
            const auto& src = tensor.v1;
            if (!src.name || std::strcmp(src.name, name)) continue;
            check(src.dataType == QNN_DATATYPE_FLOAT_32 && src.rank == N && src.dimensions &&
                  std::equal(dims, dims+N, src.dimensions), name);
            target = QNN_TENSOR_INIT;
            auto& dst = target.v1;
            dst.id = src.id;
            dst.name = name;
            dst.type = src.type;
            dst.dataFormat = src.dataFormat;
            dst.dataType = src.dataType;
            dst.rank = N;
            dst.dimensions = dims;
            dst.memType = QNN_TENSORMEMTYPE_RAW;
            uint32_t bytes = sizeof(float);
            for (auto dim: dims) bytes *= dim;
            dst.clientBuf = {data, bytes};
            return;
        }
        throw std::runtime_error(name);
    }
    uint32_t fShape[3]{1,uint32_t(rows),560}, bShape[4]{1,1,1,uint32_t(rows)},
             mShape[3]{1,uint32_t(rows),1}, yShape[3]{1,uint32_t(rows),uint32_t(width)};
    template<class Graph>
    void describe(const Graph& g) {
        check(g.graphName && !std::strcmp(g.graphName, graphName) &&
              g.numGraphInputs == 3 && g.numGraphOutputs == 1, "Unexpected speech QNN graph");
        bind(inputs[0], g.graphInputs, 3, "fbank", fShape, features.data());
        bind(inputs[1], g.graphInputs, 3, "attention_bias", bShape, bias.data());
        bind(inputs[2], g.graphInputs, 3, "frame_mask", mShape, valid.data());
        bind(output, g.graphOutputs, 1, width == 512 ? "encoder_out" : "logits", yShape, nullptr);
    }
    template<class Info>
    void describeBinary(const Info& info) {
        check(info.numGraphs == 1 && info.graphs, "Invalid QNN graph count");
        auto& g = info.graphs[0];
        switch (g.version) {
            case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1: return describe(g.graphInfoV1);
            case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2: return describe(g.graphInfoV2);
            case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3: return describe(g.graphInfoV3);
            default: throw std::runtime_error("Invalid QNN graph version");
        }
    }
    void initialize() {
        const auto& htp = provider<QnnInterface_t, decltype(&QnnInterface_getProviders)>(
            "libQnnHtp.so", "QnnInterface_getProviders");
        check(htp.apiVersion.coreApiVersion.major == QNN_API_VERSION_MAJOR &&
              htp.apiVersion.coreApiVersion.minor >= QNN_API_VERSION_MINOR, "Incompatible HTP runtime");
        api = htp.QNN_INTERFACE_VER_NAME;
        check(api.backendCreate(nullptr,nullptr,&backend)==QNN_SUCCESS, "HTP backend");
        check(api.deviceCreate(nullptr,nullptr,&device)==QNN_SUCCESS, "HTP device");
    }

    void open(void* buffer, size_t length) {
        initialize();
        const auto& sys = provider<QnnSystemInterface_t, decltype(&QnnSystemInterface_getProviders)>(
            "libQnnSystem.so", "QnnSystemInterface_getProviders");
        check(sys.systemApiVersion.major == QNN_SYSTEM_API_VERSION_MAJOR &&
              sys.systemApiVersion.minor >= QNN_SYSTEM_API_VERSION_MINOR, "Incompatible QAIRT runtime");
        const auto& system = sys.QNN_SYSTEM_INTERFACE_VER_NAME;
        QnnSystemContext_Handle_t handle = nullptr;
        check(system.systemContextCreate(&handle) == QNN_SUCCESS, "QNN system context");
        std::unique_ptr<void,decltype(system.systemContextFree)> guard(handle,system.systemContextFree);
        const QnnSystemContext_BinaryInfo_t* info = nullptr;
        Qnn_ContextBinarySize_t size = 0;
        check(system.systemContextGetBinaryInfo(handle,buffer,length,&info,&size)==QNN_SUCCESS && info,
              "QNN context metadata");
        switch (info->version) {
            case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1: describeBinary(info->contextBinaryInfoV1); break;
            case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2: describeBinary(info->contextBinaryInfoV2); break;
            case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3: describeBinary(info->contextBinaryInfoV3); break;
            default: throw std::runtime_error("Invalid QNN binary version");
        }
        performanceMode();
        check(api.contextCreateFromBinary(backend,device,nullptr,buffer,length,&context,nullptr)==QNN_SUCCESS,
              "HTP context load");
        check(api.graphRetrieve(context,graphName,&graph)==QNN_SUCCESS, "HTP graph");
    }

    bool run(const float* x, int frames, float pad, float* y) {
        if (!x || !y || frames < 1 || frames > rows) return false;
        std::copy_n(x, frames*560, features.begin());
        std::fill(features.begin()+frames*560,features.end(),0.f);
        for (int i=0; i<rows; ++i) {
            valid[i] = i < frames ? 1.f : 0.f;
            bias[i] = i < frames ? 0.f : pad;
        }
        output.v1.clientBuf.data = y;
        auto status = api.graphExecute(graph,inputs.data(),inputs.size(),&output,1,nullptr,nullptr);
        output.v1.clientBuf.data = nullptr;
        return status == QNN_SUCCESS && std::all_of(y,y+frames*width,[](float v){ return std::isfinite(v); });
    }
};

// Both a newly compiled context and an explicitly restored BIN must run on this HTP.
void probeBinary(void* buffer, size_t size, int seconds = 0) {
    auto probe = std::make_unique<Encoder>(seconds);
    probe->open(buffer, size);
    auto output = std::make_unique<float[]>(probe->rows*probe->width);
    float silence[560]{};
    check(probe->run(silence, 1, -120.f, output.get()), "HTP inference check");
}

// Only the digest-pinned model library in private app storage reaches this entry point.
// Let the HTP device choose its architecture, SoC and VTCM size.
void compileModel(const char* path, int fd, int seconds = 0) {
    using namespace qnn_wrapper_api;
    using Compose = ModelError_t (*)(Qnn_BackendHandle_t, QNN_INTERFACE_VER_TYPE,
        Qnn_ContextHandle_t, const GraphConfigInfo_t**, uint32_t, GraphInfoPtr_t**,
        uint32_t*, bool, QnnLog_Callback_t, QnnLog_Level_t);
    using Release = ModelError_t (*)(GraphInfoPtr_t**, uint32_t);
    std::unique_ptr<void,decltype(&dlclose)> lib(dlopen(path, RTLD_NOW | RTLD_LOCAL), dlclose);
    if (!lib) throw std::runtime_error(dlerror());
    auto compose = reinterpret_cast<Compose>(dlsym(lib.get(), "QnnModel_composeGraphs"));
    auto release = reinterpret_cast<Release>(dlsym(lib.get(), "QnnModel_freeGraphsInfo"));
    check(compose && release, "Missing QNN model symbols");
    auto owner = std::make_unique<Encoder>();
    owner->initialize();
    auto& api = owner->api;
    check(api.contextCreate(owner->backend, owner->device, nullptr, &owner->context) == QNN_SUCCESS,
          "HTP context creation");
    QnnHtpGraph_CustomConfig_t opt{};
    opt.option = QNN_HTP_GRAPH_CONFIG_OPTION_OPTIMIZATION;
    opt.optimizationOption = {QNN_HTP_GRAPH_OPTIMIZATION_TYPE_FINALIZE_OPTIMIZATION_FLAG, 3.f};
    QnnGraph_Config_t config = QNN_GRAPH_CONFIG_INIT;
    config.option = QNN_GRAPH_CONFIG_OPTION_CUSTOM;
    config.customConfig = &opt;
    const QnnGraph_Config_t* configs[] = {&config, nullptr};
    char sv[] = "svmask", fun[] = "funmask";
    char* name = seconds ? sv : fun;
    GraphConfigInfo_t settings{name, configs};
    const GraphConfigInfo_t* graphs[] = {&settings};
    GraphInfoPtr_t* info = nullptr;
    uint32_t count = 0;
    auto status = compose(owner->backend, api, owner->context, graphs, 1, &info, &count,
                          false, nullptr, QNN_LOG_LEVEL_ERROR);
    auto cleanup = [&](GraphInfoPtr_t* p) { release(&p, count); };
    std::unique_ptr<GraphInfoPtr_t, decltype(cleanup)> guard(info, cleanup);
    check(status == MODEL_NO_ERROR && count == 1 && info && info[0] && info[0]->graph &&
          info[0]->graphName && !std::strcmp(info[0]->graphName, name), "HTP graph composition");
    check(api.graphFinalize(info[0]->graph, nullptr, nullptr) == QNN_SUCCESS, "HTP graph finalize");

    Qnn_ContextBinarySize_t size = 0, written = 0;
    check(api.contextGetBinarySize(owner->context, &size) == QNN_SUCCESS &&
          size > 0 && size <= INT32_MAX, "Invalid HTP context size");
    // Reserve storage before touching the mapping so running out of space cannot cause SIGBUS.
    check(posix_fallocate(fd, 0, size) == 0, "Cannot allocate HTP cache file");
    void* buffer = mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    check(buffer != MAP_FAILED, "Cannot map HTP cache file");
    auto unmap = [size](void* p) { munmap(p, size); };
    std::unique_ptr<void, decltype(unmap)> mapping(buffer, unmap);
    check(api.contextGetBinary(owner->context, buffer, size, &written) == QNN_SUCCESS &&
          written > 0 && written <= size, "HTP context export");
    check(msync(buffer, written, MS_SYNC) == 0 && ftruncate(fd, written) == 0, "Cannot save HTP cache");
    guard.reset();
    owner.reset();
    lib.reset();
    probeBinary(buffer, written, seconds);
}
}

extern "C" JNIEXPORT void JNICALL Java_com_subtitleedit_util_FunAsrQnnCompiler_validate(
        JNIEnv* env, jobject, jobject bytes) {
    try {
        void* buffer = env->GetDirectBufferAddress(bytes);
        const auto size = env->GetDirectBufferCapacity(bytes);
        check(buffer && size > 0 && size <= INT32_MAX, "Invalid HTP context buffer");
        probeBinary(buffer, static_cast<size_t>(size));
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/io/IOException"), e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_subtitleedit_util_FunAsrQnnCompiler_compile(
        JNIEnv* env, jobject, jstring path, jint fd) {
    const char* source = env->GetStringUTFChars(path, nullptr);
    if (!source) return;
    try {
        compileModel(source, fd);
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/io/IOException"), e.what());
    }
    env->ReleaseStringUTFChars(path, source);
}

#define EXPORT extern "C" __attribute__((visibility("default")))
EXPORT void* funasr_qnn_open(void* buffer, size_t size, char* error, size_t cap) {
    try {
        auto encoder = std::make_unique<Encoder>();
        encoder->open(buffer,size);
        return encoder.release();
    } catch (const std::exception& e) {
        std::snprintf(error,cap,"%s",e.what());
        return nullptr;
    }
}
EXPORT bool funasr_qnn_run(void* state, const float* x, int rows, float pad, float* y) {
    return static_cast<Encoder*>(state)->run(x,rows,pad,y);
}
EXPORT void funasr_qnn_close(void* state) { delete static_cast<Encoder*>(state); }

extern "C" JNIEXPORT void JNICALL Java_com_subtitleedit_util_SenseVoiceQnn_compile(
        JNIEnv* env, jobject, jstring path, jint fd, jint seconds) {
    const char* source = env->GetStringUTFChars(path, nullptr);
    if (!source) return;
    try {
        compileModel(source, fd, seconds);
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/io/IOException"), e.what());
    }
    env->ReleaseStringUTFChars(path, source);
}

EXPORT void* sensevoice_qnn_open(void* buffer, size_t size, int seconds, char* error, size_t cap) {
    try {
        auto encoder = std::make_unique<Encoder>(seconds);
        encoder->open(buffer, size);
        return encoder.release();
    } catch (const std::exception& e) {
        std::snprintf(error, cap, "%s", e.what());
        return nullptr;
    }
}
