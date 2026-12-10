package dev.vfyjxf.cirrus.api.content

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch
import dev.vfyjxf.cirrus.api.content.render.RenderOptions
import dev.vfyjxf.cirrus.api.content.render.StackRenderer
import dev.vfyjxf.cirrus.api.content.value.ContentStack
import net.minecraft.network.chat.Component

extension [T, S](stack: ContentStack[T, S]) {

  inline def submit(
    batch: ContentRenderBatch,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    options: RenderOptions = RenderOptions.decorated
  )(using renderer: StackRenderer[T, S]): Unit = {
    renderer.submit(batch, stack, x, y, width, height, options)
  }

  inline def submitBase(
    batch: ContentRenderBatch,
    x: Int,
    y: Int,
    width: Int,
    height: Int
  )(using renderer: StackRenderer[T, S]): Unit = {
    renderer.submitBase(batch, stack, x, y, width, height)
  }

  inline def name(using renderer: StackRenderer[T, S]): Component = {
    renderer.getName(stack.value)
  }
}
