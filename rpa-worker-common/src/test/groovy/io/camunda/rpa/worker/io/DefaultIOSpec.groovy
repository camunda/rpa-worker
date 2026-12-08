package io.camunda.rpa.worker.io

import io.netty.buffer.UnpooledByteBufAllocator
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.core.io.buffer.NettyDataBuffer
import org.springframework.core.io.buffer.NettyDataBufferFactory
import reactor.core.Exceptions
import reactor.core.publisher.Flux
import reactor.core.scheduler.Schedulers
import spock.lang.Specification
import spock.lang.TempDir

import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

class DefaultIOSpec extends Specification {

	@TempDir
	Path tempDir

	DefaultIO io = new DefaultIO(Schedulers.boundedElastic())

	/*
	 * Netty allocates direct buffers from a shared Arena on Java 25. On Windows, an AsynchronousFileChannel rejects
	 * those buffers: "ByteBuffer derived from closeable shared sessions not supported".
	 * https://github.com/camunda/rpa-worker/issues/265
	 */
	void "Writes direct buffers from a shared Arena to a file"() {
		given:
		Path destination = tempDir.resolve("script.rpa")
		Arena arena = Arena.ofShared()

		and:
		ByteBuffer first = sharedArenaBuffer(arena, "first ")
		ByteBuffer second = sharedArenaBuffer(arena, "second")

		when:
		io.write(Flux.just(
				DefaultDataBufferFactory.sharedInstance.wrap(first),
				DefaultDataBufferFactory.sharedInstance.wrap(second)), destination).block()

		then:
		Files.readString(destination) == "first second"

		cleanup:
		arena?.close()
	}

	void "Replaces the contents of an existing file"() {
		given:
		Path destination = tempDir.resolve("script.rpa")
		Files.writeString(destination, "old contents that are longer")

		when:
		io.write(Flux.just(DefaultDataBufferFactory.sharedInstance.wrap("new".bytes)), destination).block()

		then:
		Files.readString(destination) == "new"
	}

	void "Releases the buffers it writes"() {
		given:
		NettyDataBufferFactory factory = new NettyDataBufferFactory(UnpooledByteBufAllocator.DEFAULT)
		NettyDataBuffer buffer = factory.wrap("contents".bytes)

		when:
		io.write(Flux.just(buffer), tempDir.resolve("file")).block()

		then:
		buffer.nativeBuffer.refCnt() == 0
	}

	void "Fails when the file cannot be opened"() {
		when:
		io.write(Flux.just(DefaultDataBufferFactory.sharedInstance.wrap("x".bytes)),
				tempDir.resolve("missing-dir/file")).block()

		then:
		Exception thrown = thrown()
		Exceptions.unwrap(thrown) instanceof NoSuchFileException
	}

	void "Does not leave the file open"() {
		given:
		Path destination = tempDir.resolve("file")

		when:
		io.write(Flux.just(DefaultDataBufferFactory.sharedInstance.wrap("x".bytes)), destination).block()

		then: "Windows refuses to delete a file that is still open"
		Files.deleteIfExists(destination)
	}

	private static ByteBuffer sharedArenaBuffer(Arena arena, String contents) {
		byte[] bytes = contents.getBytes(StandardCharsets.UTF_8)
		ByteBuffer buffer = arena.allocate(bytes.length).asByteBuffer()
		buffer.put(bytes).flip()
		return buffer
	}
}
