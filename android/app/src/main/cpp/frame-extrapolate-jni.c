// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <string.h>

typedef void (*PFN_glExtrapolateTex2DQCOM)(GLuint src1, GLuint src2, GLuint output, GLfloat scale_factor);

static PFN_glExtrapolateTex2DQCOM s_extrapolate_tex_2d = NULL;

JNIEXPORT jboolean JNICALL
Java_com_metallic_chiaki_stream_QualcommFrameExtrapolation_load(JNIEnv *env, jclass clazz)
{
	(void)env;
	(void)clazz;
	const char *extensions = (const char *)glGetString(GL_EXTENSIONS);
	if(!extensions || !strstr(extensions, "GL_QCOM_frame_extrapolation"))
		return JNI_FALSE;
	s_extrapolate_tex_2d = (PFN_glExtrapolateTex2DQCOM)eglGetProcAddress("glExtrapolateTex2DQCOM");
	return s_extrapolate_tex_2d ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_metallic_chiaki_stream_QualcommFrameExtrapolation_extrapolate(
	JNIEnv *env, jclass clazz, jint olderTex, jint newerTex, jint outputTex, jfloat scaleFactor)
{
	(void)env;
	(void)clazz;
	if(!s_extrapolate_tex_2d)
		return -1;
	for(int i = 0; i < 8 && glGetError() != GL_NO_ERROR; i++);
	s_extrapolate_tex_2d((GLuint)olderTex, (GLuint)newerTex, (GLuint)outputTex, scaleFactor);
	return (jint)glGetError();
}

JNIEXPORT jstring JNICALL
Java_com_metallic_chiaki_stream_QualcommFrameExtrapolation_getGpuRenderer(JNIEnv *env, jclass clazz)
{
	(void)clazz;
	const char *renderer = (const char *)glGetString(GL_RENDERER);
	return (*env)->NewStringUTF(env, renderer ? renderer : "Unknown GPU");
}
