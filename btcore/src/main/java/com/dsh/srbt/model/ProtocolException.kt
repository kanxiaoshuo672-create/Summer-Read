package com.dsh.srbt.model

import java.io.IOException

/** 协议帧或消息字段校验失败；调用方不得把损坏输入当成正常数据继续处理。 */
class BtProtocolException(message: String) : IOException(message)
