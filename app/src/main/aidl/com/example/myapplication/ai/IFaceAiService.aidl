// 端侧 AI 推理服务（运行在 :ai 独立进程）
//
// 设计说明：
// 1. 只把"小输入、小输出"的推理搬进服务进程：
//    - 活体检测 MiniFASNetV2：输入 3*80*80 float（76 KB），输出 3 个概率
//    - 特征提取 EdgeFace：输入 3*112*112 float（150 KB），输出 512 维特征
// 2. 人脸检测 SCRFD 留在主进程：640*640*3 的 float 张量约 4.7 MB，
//    超过 Binder 单次事务上限（1 MB），搬过去就得引入 ashmem 共享内存，
//    收益远小于复杂度，因此保留在采集侧。
//
// 每次调用都携带 requestId 与 sentAtMs，服务端回填 servicePid 与
// handledAtMs，客户端据此统计请求编号、往返时延与进程 PID。

package com.example.myapplication.ai;

import com.example.myapplication.ai.LivenessReply;
import com.example.myapplication.ai.FeatureReply;

parcelable LivenessReply;
parcelable FeatureReply;

interface IFaceAiService {

    /** 服务进程的 PID。 */
    int servicePid();

    /** 一行可读的服务状态，用于调试面板。 */
    String describe();

    /** 活体 + 特征模型是否都已就绪。 */
    boolean isReady();

    /** 幂等：触发模型加载（已加载则立即返回）。 */
    void prepareModels();

    /** 活体检测。tensor 为 NCHW、RGB、0~255，长度 3*80*80。 */
    LivenessReply runLiveness(in float[] tensor, long requestId, long sentAtMs);

    /** 特征提取。tensor 为 NCHW、RGB、[-1,1]，长度 3*112*112。 */
    FeatureReply runFeature(in float[] tensor, long requestId, long sentAtMs);

    /** 测试用：让服务进程结束自己，用于验证断连与重连。 */
    void crashForTest();
}
