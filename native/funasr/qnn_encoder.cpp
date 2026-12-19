// Build with QAIRT 2.40.0.251030 and the Android NDK. Only the QNN edition ships this library.
#include <QnnInterface.h>
#include <System/QnnSystemInterface.h>
#include <HTP/QnnHtpDevice.h>
#include <HTP/QnnHtpPerfInfrastructure.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <memory>
#include <stdexcept>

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
    std::array<float,133> bias{}, valid{};
    std::array<float,133*560> features{};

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
    uint32_t fShape[3]{1,133,560}, bShape[4]{1,1,1,133}, mShape[3]{1,133,1}, yShape[3]{1,133,512};
    template<class Graph>
    void describe(const Graph& g) {
        check(g.graphName && !std::strcmp(g.graphName, "funmask") &&
              g.numGraphInputs == 3 && g.numGraphOutputs == 1, "Unexpected FunASR QNN graph");
        bind(inputs[0], g.graphInputs, 3, "fbank", fShape, features.data());
        bind(inputs[1], g.graphInputs, 3, "attention_bias", bShape, bias.data());
        bind(inputs[2], g.graphInputs, 3, "frame_mask", mShape, valid.data());
        bind(output, g.graphOutputs, 1, "encoder_out", yShape, nullptr);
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
    void open(void* buffer, size_t length) {
        const auto& htp = provider<QnnInterface_t, decltype(&QnnInterface_getProviders)>(
            "libQnnHtp.so", "QnnInterface_getProviders");
        const auto& sys = provider<QnnSystemInterface_t, decltype(&QnnSystemInterface_getProviders)>(
            "libQnnSystem.so", "QnnSystemInterface_getProviders");
        check(htp.apiVersion.coreApiVersion.major == QNN_API_VERSION_MAJOR &&
              htp.apiVersion.coreApiVersion.minor >= QNN_API_VERSION_MINOR &&
              sys.systemApiVersion.major == QNN_SYSTEM_API_VERSION_MAJOR &&
              sys.systemApiVersion.minor >= QNN_SYSTEM_API_VERSION_MINOR, "Incompatible QAIRT runtime");
        api = htp.QNN_INTERFACE_VER_NAME;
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
        check(api.backendCreate(nullptr,nullptr,&backend)==QNN_SUCCESS, "HTP backend");
        check(api.deviceCreate(nullptr,nullptr,&device)==QNN_SUCCESS, "HTP device");
        performanceMode();
        check(api.contextCreateFromBinary(backend,device,nullptr,buffer,length,&context,nullptr)==QNN_SUCCESS,
              "HTP context load");
        check(api.graphRetrieve(context,"funmask",&graph)==QNN_SUCCESS, "HTP graph");
    }

    bool run(const float* x, int frames, float pad, float* y) {
        if (!x || !y || frames < 1 || frames > 133) return false;
        std::copy_n(x, frames*560, features.begin());
        std::fill(features.begin()+frames*560,features.end(),0.f);
        for (int i=0; i<133; ++i) {
            valid[i] = i < frames ? 1.f : 0.f;
            bias[i] = i < frames ? 0.f : pad;
        }
        output.v1.clientBuf.data = y;
        auto status = api.graphExecute(graph,inputs.data(),inputs.size(),&output,1,nullptr,nullptr);
        output.v1.clientBuf.data = nullptr;
        return status == QNN_SUCCESS && std::all_of(y,y+frames*512,[](float v){ return std::isfinite(v); });
    }
};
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
