package io.antmedia.rest;

import io.antmedia.AntMediaApplicationAdapter;
import io.antmedia.StreamIdValidator;
import io.antmedia.datastore.db.types.Broadcast;
import io.antmedia.plugin.ClipCreatorPlugin;
import io.antmedia.plugin.ClipRecordingCoverage;
import io.antmedia.plugin.Mp4CreationResponse;
import io.antmedia.rest.model.Result;
import io.lindstrom.m3u8.model.MediaPlaylist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.ServletContext;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import java.util.List;

import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.context.WebApplicationContext;

@Component
@Path("/clip-creator")
public class ClipCreatorRestService {

	@Context
	protected ServletContext servletContext;
	
	@Operation(description = "Starts periodic recording with the given period in seconds. If there is an active periodic recording, it stops that and starts a new one.")
	@POST
	@Path("/periodic-recording/{periodSeconds}")
	@Produces({MediaType.APPLICATION_JSON})
	public Result startPeriodicRecording(@Parameter(description = "Recording interval in seconds", required = true) @PathParam("periodSeconds") int periodSeconds) {
		ClipCreatorPlugin clipCreator = getPluginApp();
		return clipCreator.startPeriodicRecording(periodSeconds);
	}
	
	
	@Operation(description = "Stops the periodic recording and stops the recording of all active streams")
	@DELETE
	@Path("/periodic-recording")
	@Produces({MediaType.APPLICATION_JSON})
	public Result stopPeriodicRecording() {
		ClipCreatorPlugin clipCreator = getPluginApp();
		return clipCreator.stopPeriodicRecording();
	}
	

	@Operation(description = "Get the mp4 recording for the moment it's called since the last recording moment")
	@POST
	@Path("/mp4/{streamId}")
	@Produces({MediaType.APPLICATION_JSON, MediaType.APPLICATION_OCTET_STREAM})
	public Response createMp4(
			@Parameter(description = "streamId of the broadcast that recording will be created", required = true) @PathParam("streamId") String streamId,
			@Parameter(description = "The download option. If it's true, server returns the created mp4 file", required = true) @QueryParam("returnFile") @DefaultValue("false") boolean returnFile) 
	{

		
		ClipCreatorPlugin clipCreator = getPluginApp();

		Broadcast broadcast = clipCreator.getDataStore().get(streamId);
		if (broadcast == null) {
			return Response.status(Status.EXPECTATION_FAILED)
					.entity(new Result(false, "No broadcast exists for stream " + streamId)).build();
		}

		Mp4CreationResponse response = clipCreator.convertHlsToMp4(broadcast, false);
		if (response == null || !response.isSuccess()) {
			return Response.status(Status.EXPECTATION_FAILED)
					.entity(new Result(false, response != null ? response.getMessage() : "Mp4 creation failed"))
					.build();
		}

		if (returnFile) {
			return Response.ok(response.getFile())
					.header("Content-Disposition", "attachment; filename=\"" + response.getFile().getName() + "\"")
					.header("X-vodId", response.getVodId())
					.build();
		} else {
			Result result = new Result(true,  "MP4 created successfully for stream " + streamId);
			result.setDataId(response.getVodId());
			return Response.ok(result)
					.build();
		}

	}
	
	@Operation(description = "Create an MP4 clip from HLS segments between two UTC timestamps for the given stream. " +
			"The segments must still be present on disk — i.e. the requested range must lie within the HLS retention window " +
			"(controlled by the app's hlsListSize × hlsTime when running in live mode with hls_flags=delete_segments).")
	@POST
	@Path("/mp4/{streamId}/range")
	@Produces({MediaType.APPLICATION_JSON, MediaType.APPLICATION_OCTET_STREAM})
	public Response createMp4Range(
			@Parameter(description = "streamId of the broadcast that the clip will be created for", required = true) @PathParam("streamId") String streamId,
			@Parameter(description = "Inclusive start of the clip range, in UTC milliseconds since epoch", required = true) @QueryParam("startTimestamp") long startTimestamp,
			@Parameter(description = "Inclusive end of the clip range, in UTC milliseconds since epoch", required = true) @QueryParam("endTimestamp") long endTimestamp,
			@Parameter(description = "If true, returns the MP4 file content. If false, returns a JSON Result with the vodId.") @QueryParam("returnFile") @DefaultValue("false") boolean returnFile)
	{
		ClipCreatorPlugin clipCreator = getPluginApp();

		if (!StreamIdValidator.isStreamIdValid(streamId)) {
			return Response.status(Status.BAD_REQUEST).entity(new Result(false, "Invalid stream ID.")).build();
		}
		if (startTimestamp <= 0) {
			return Response.status(Status.BAD_REQUEST)
					.entity(new Result(false, "startTimestamp must be positive")).build();
		}
		if (endTimestamp <= startTimestamp) {
			return Response.status(Status.BAD_REQUEST)
					.entity(new Result(false, "endTimestamp must be greater than startTimestamp")).build();
		}

		long now = System.currentTimeMillis();
		if (endTimestamp > now) {
			return Response.status(Status.BAD_REQUEST)
					.entity(new Result(false, "endTimestamp must not be in the future")).build();
		}

		int maxClipDurationSeconds = clipCreator.getClipCreatorSettings().getMaxClipDurationSeconds();
		long requestedDurationMs = endTimestamp - startTimestamp;
		if (requestedDurationMs > 1000L * maxClipDurationSeconds) {
			return Response.status(Status.BAD_REQUEST)
					.entity(new Result(false, "Requested clip duration exceeds maxClipDurationSeconds=" + maxClipDurationSeconds
							+ ". Raise the plugin setting if you need longer clips.")).build();
		}

		Broadcast broadcast = clipCreator.getDataStore().get(streamId);
		if (broadcast == null) {
			return Response.status(Status.EXPECTATION_FAILED)
					.entity(new Result(false, "No broadcast exists for stream " + streamId)).build();
		}

		// returnFile=true is synchronous: the caller wants the bytes in this response, so we must
		// block until ffmpeg finishes. returnFile=false (default) is asynchronous: we return the
		// vodId immediately and create the (potentially multi-hour) clip in the background.
		if (returnFile) {
			Mp4CreationResponse response = clipCreator.convertHlsToMp4Range(broadcast, startTimestamp, endTimestamp);
			if (response == null || !response.isSuccess()) {
				return Response.status(Status.EXPECTATION_FAILED)
						.entity(new Result(false, rangeFailureMessage(response)))
						.build();
			}
			return Response.ok(response.getFile())
					.header("Content-Disposition", "attachment; filename=\"" + response.getFile().getName() + "\"")
					.header("X-vodId", response.getVodId())
					.build();
		}

		Mp4CreationResponse response = clipCreator.convertHlsToMp4RangeAsync(broadcast, startTimestamp, endTimestamp);
		if (response == null || !response.isSuccess()) {
			// only the cheap up-front validation runs before we return, so a failure here means
			// no playlist / no segments in range — the background job was never started.
			return Response.status(Status.EXPECTATION_FAILED)
					.entity(new Result(false, rangeFailureMessage(response)))
					.build();
		}

		// 202 Accepted: the clip is being produced. The caller polls the vodId
		// (GET /rest/v2/vods/{vodId} -> processStatus) or waits for the vodReady webhook.
		Result result = new Result(true, "MP4 creation started for stream " + streamId
				+ ". Poll the returned vodId or wait for the vodReady webhook for completion.");
		result.setDataId(response.getVodId());
		return Response.status(Status.ACCEPTED).entity(result).build();
	}

	@GET
	@Path("/mp4/{streamId}/recording-range")
	@Produces(MediaType.APPLICATION_JSON)
	public Response recordingCoverage(@PathParam("streamId") String streamId, @QueryParam("from") long from) {
		long now = System.currentTimeMillis();
		if (from <= 0 || from > now || !StreamIdValidator.isStreamIdValid(streamId)) {
			return Response.status(Status.BAD_REQUEST).build();
		}
		var plugin = getPluginApp();
		Broadcast stream = plugin.getDataStore().get(streamId);
		if (stream == null) {
			return Response.status(Status.NOT_FOUND).build();
		}
		var coverage = ClipRecordingCoverage.read((AntMediaApplicationAdapter) plugin.getApplication(), stream, from, now);
		return Response.ok(coverage).header("Cache-Control", "no-store").build();
	}

	@POST
	@Path("/mp4/{streamId}/recording-range")
	@Produces(MediaType.APPLICATION_JSON)
	public Response createRecordingClip(@PathParam("streamId") String streamId,
			@QueryParam("startTimestamp") long start, @QueryParam("endTimestamp") long end) {
		long now = System.currentTimeMillis();
		if (start <= 0 || end <= start || end > now || !StreamIdValidator.isStreamIdValid(streamId)) {
			return createMp4Range(streamId, start, end, false);
		}
		var plugin = getPluginApp();
		Broadcast stream = plugin.getDataStore().get(streamId);
		if (stream == null) {
			return Response.status(Status.NOT_FOUND).build();
		}
		var coverage = ClipRecordingCoverage.read((AntMediaApplicationAdapter) plugin.getApplication(), stream, start, now);
		if (!coverage.recordingEnabled()) {
			return Response.status(Status.CONFLICT)
					.entity(new Result(false, "Recording is turned off for this camera.")).build();
		}
		if (coverage.ranges().stream().noneMatch(range -> range.start() <= start && range.end() >= end)) {
			return Response.status(Status.CONFLICT)
					.entity(new Result(false, "Choose a range within the recorded footage.")).build();
		}
		return createMp4Range(streamId, start, end, false);
	}

	private static String rangeFailureMessage(Mp4CreationResponse response) {
		String message = response != null && response.getMessage() != null
				? response.getMessage()
				: "MP4 creation failed";
		return message + " (the requested range may be outside the HLS retention window or the stream had no data then)";
	}

	@Operation(description = "Delete the mp4 files in the disk that are not recorded in the database. If there are unmatched files, it may delete them according to the parameter ")
	@ApiResponses(value = {
			@ApiResponse(responseCode = "200", description = "If there are unmatched files or not deleted them Result#success is false. If operations are successfull, its value is true. It gives extra information in the message field",
					content = @Content(
							mediaType = "application/json",
							schema = @Schema(implementation = Result.class)
							))
	})
	@DELETE
	@Path("/mp4-not-in-db")
	@Produces({MediaType.APPLICATION_JSON})
	public Result deleteMp4sNotInDB() 
	{
		ClipCreatorPlugin clipCreator = getPluginApp();
		return clipCreator.deleteMp4sNotInDB();
		
	}
	
	

	private ClipCreatorPlugin getPluginApp() {
		ApplicationContext appCtx = (ApplicationContext) servletContext.getAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE);
		return (ClipCreatorPlugin) appCtx.getBean("plugin.clip-creator");
	}

	public ServletContext getServletContext() {
		return servletContext;
	}

	public void setServletContext(ServletContext servletContext) {
		this.servletContext = servletContext;
	}

}
