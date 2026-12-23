#pragma once
#include <GLES2/gl2.h>
#include <cmath>
#include <stdint.h>
#include "airplay/airplay_bars.h"

namespace planar {
// A fresh EGL context belongs to one decoder callback thread. GL objects live
// until its context goes away. No frame pointers survive the JNI call.
inline GLuint shader(GLenum type, const char* src) {
    GLuint name = glCreateShader(type);
    glShaderSource(name, 1, &src, nullptr);
    glCompileShader(name);
    GLint ok = 0;
    glGetShaderiv(name, GL_COMPILE_STATUS, &ok);
    if (ok) return name;
    glDeleteShader(name);
    return 0;
}

inline bool init(jint* state) {
    GLuint vs = shader(GL_VERTEX_SHADER, R"(
        attribute vec2 pos;
        varying vec2 uv;
        uniform vec4 extent;
        void main() {
            gl_Position = vec4(pos * extent.zw, 0.0, 1.0);
            uv = (pos * vec2(0.5,-0.5) + 0.5) * extent.xy;
        })");
    GLuint fs = shader(GL_FRAGMENT_SHADER, R"(
        precision mediump float;
        varying vec2 uv;
        uniform sampler2D yPlane, uPlane, vPlane;
        uniform vec2 levels;
        uniform vec4 matrix;
        void main() {
            float y = (texture2D(yPlane,uv).r - levels.x) * levels.y;
            vec2 c = vec2(texture2D(uPlane,uv).r,texture2D(vPlane,uv).r) - vec2(128.0/255.0);
            vec3 rgb = vec3(y) + 1.28 * vec3(matrix.x*c.y, dot(matrix.yz,c),matrix.w*c.x);
            gl_FragColor = vec4(clamp(rgb,0.0,1.0),1.0);
        })");
    if (!vs || !fs) return false;
    GLuint program = glCreateProgram();
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glBindAttribLocation(program, 0, "pos");
    glLinkProgram(program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) return false;
    glUseProgram(program);
    state[0] = jint(program);
    GLuint textures[3];
    glGenTextures(3,textures);
    const char* names[] = {"yPlane","uPlane","vPlane","extent","levels","matrix"};
    for (int i=0; i<6; ++i) {
        GLint loc = glGetUniformLocation(program,names[i]);
        if (loc < 0) return false;
        if (i>=3) { state[i+1]=loc; continue; }
        glUniform1i(loc,i);
        state[1+i]=jint(textures[i]);
        glActiveTexture(GL_TEXTURE0+i);
        glBindTexture(GL_TEXTURE_2D,textures[i]);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    }
    glPixelStorei(GL_UNPACK_ALIGNMENT,1);
    glDisable(GL_DITHER);
    glEnableVertexAttribArray(0);
    return glGetError()==GL_NO_ERROR;
}

inline bool draw(jint* s, const uint8_t* pixels, int64_t bytes, int iw, int ih, int stride,
                 int slice, int sw, int sh, bool full, bool sd, int zoom) {
    if (iw<1 || ih<1 || stride<iw || slice<ih || stride>4096 || slice>4096 ||
        (stride&1) || (slice&1) || sw<1 || sw>8192 || sh<1 || sh>8192) return false;
    if (pixels) {
        if (bytes < int64_t(stride)*slice*3/2) return false;
        if (!s[0] && !init(s)) return false;
        for (int i=0;i<3;++i) {
            int w = i ? stride/2 : stride, h = i ? slice/2 : slice;
            glActiveTexture(GL_TEXTURE0+i);
            glBindTexture(GL_TEXTURE_2D,GLuint(s[i+1]));
            // Respecify storage. Updating a texture still being sampled stalls this Mali GPU.
            glTexImage2D(GL_TEXTURE_2D,0,GL_LUMINANCE,w,h,0,GL_LUMINANCE,GL_UNSIGNED_BYTE,pixels);
            pixels += w*h;
        }
        s[8]=stride;
        s[9]=slice;
    } else if (!s[0] || s[8]!=stride || s[9]!=slice) return false;
    const auto extent = airplay::fit(iw,ih,sw,sh,zoom>0);
    // Clip the quad on the GPU, with no oversized Android surface or pixel readback.
    // Texture coordinates always span the source. Apply scaling only to clip positions.
    static constexpr GLfloat points[] = {-1,-1, 1,-1, -1,1, 1,1};
    glViewport(0,0,sw,sh);
    glClear(GL_COLOR_BUFFER_BIT);
    glUniform4f(s[4],float(iw)/stride,float(ih)/slice,extent.x,extent.y);
    glUniform2f(s[5],full ? 0.f : 16.f/255,full ? 1.f : 255.f/219);
    const float k = full ? 1.f : 255.f/224;
    if (sd) glUniform4f(s[6],1.402f*k,-.344136f*k,-.714136f*k,1.772f*k);
    else glUniform4f(s[6],1.5748f*k,-.187324f*k,-.468124f*k,1.8556f*k);
    glVertexAttribPointer(0,2,GL_FLOAT,GL_FALSE,0,points);
    glDrawArrays(GL_TRIANGLE_STRIP,0,4);
    return glGetError()==GL_NO_ERROR;
}
}
